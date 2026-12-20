package ch.rmy.android.http_shortcuts.activities.editor

import android.app.Application
import androidx.lifecycle.viewModelScope
import ch.rmy.android.framework.extensions.awaitNonNull
import ch.rmy.android.framework.extensions.context
import ch.rmy.android.framework.extensions.logInfo
import ch.rmy.android.framework.extensions.toLocalizable
import ch.rmy.android.framework.utils.UUIDUtils.newUUID
import ch.rmy.android.framework.utils.localization.Localizable
import ch.rmy.android.framework.utils.localization.QuantityStringLocalizable
import ch.rmy.android.framework.utils.localization.StringResLocalizable
import ch.rmy.android.framework.viewmodel.BaseViewModel
import ch.rmy.android.framework.viewmodel.ViewModelScope
import ch.rmy.android.http_shortcuts.R
import ch.rmy.android.http_shortcuts.activities.editor.usecases.FetchFaviconUseCase
import ch.rmy.android.http_shortcuts.activities.execute.ExecuteDialogHandler
import ch.rmy.android.http_shortcuts.activities.execute.ExecuteDialogState
import ch.rmy.android.http_shortcuts.activities.execute.ExecutionStarter
import ch.rmy.android.http_shortcuts.data.domains.categories.CategoryId
import ch.rmy.android.http_shortcuts.data.domains.request_headers.RequestHeaderRepository
import ch.rmy.android.http_shortcuts.data.domains.request_parameters.RequestParameterRepository
import ch.rmy.android.http_shortcuts.data.domains.shortcuts.ShortcutId
import ch.rmy.android.http_shortcuts.data.domains.shortcuts.ShortcutRepository
import ch.rmy.android.http_shortcuts.data.domains.shortcuts.TemporaryShortcutRepository
import ch.rmy.android.http_shortcuts.data.domains.variables.GlobalVariableRepository
import ch.rmy.android.http_shortcuts.data.enums.FileUploadType
import ch.rmy.android.http_shortcuts.data.enums.RequestBodyType
import ch.rmy.android.http_shortcuts.data.enums.SecurityPolicy
import ch.rmy.android.http_shortcuts.data.enums.ShortcutAuthenticationType
import ch.rmy.android.http_shortcuts.data.enums.ShortcutExecutionType
import ch.rmy.android.http_shortcuts.data.enums.ShortcutTriggerType
import ch.rmy.android.http_shortcuts.data.models.RequestHeader
import ch.rmy.android.http_shortcuts.data.models.RequestParameter
import ch.rmy.android.http_shortcuts.data.models.Shortcut
import ch.rmy.android.http_shortcuts.data.models.Shortcut.Companion.TEMPORARY_ID
import ch.rmy.android.http_shortcuts.data.settings.DeviceLocalPreferences
import ch.rmy.android.http_shortcuts.data.settings.SessionInfoStore
import ch.rmy.android.http_shortcuts.extensions.usesResponse
import ch.rmy.android.http_shortcuts.extensions.usesTriggerShortcuts
import ch.rmy.android.http_shortcuts.icons.Icons
import ch.rmy.android.http_shortcuts.icons.ShortcutIcon
import ch.rmy.android.http_shortcuts.navigation.NavigationArgStore
import ch.rmy.android.http_shortcuts.navigation.NavigationDestination
import ch.rmy.android.http_shortcuts.scripting.shortcuts.TriggerShortcutManager
import ch.rmy.android.http_shortcuts.sync.SyncScheduler
import ch.rmy.android.http_shortcuts.utils.MqttUtil
import ch.rmy.android.http_shortcuts.utils.ShortcutUpdateWorker
import ch.rmy.android.http_shortcuts.utils.Validation.isAcceptableHttpUrl
import ch.rmy.android.http_shortcuts.utils.Validation.isAcceptableUrl
import ch.rmy.curlcommand.CurlCommand
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@HiltViewModel
class ShortcutEditorViewModel
@Inject
constructor(
    application: Application,
    private val shortcutRepository: ShortcutRepository,
    private val temporaryShortcutRepository: TemporaryShortcutRepository,
    private val requestHeaderRepository: RequestHeaderRepository,
    private val requestParameterRepository: RequestParameterRepository,
    private val globalVariableRepository: GlobalVariableRepository,
    private val shortcutUpdateWorkerStarter: ShortcutUpdateWorker.Starter,
    private val fetchFavicon: FetchFaviconUseCase,
    private val sessionInfoStore: SessionInfoStore,
    private val dialogHandler: ExecuteDialogHandler,
    private val executionStarter: ExecutionStarter,
    private val navigationArgStore: NavigationArgStore,
    private val deviceLocalPreferences: DeviceLocalPreferences,
    private val syncScheduler: SyncScheduler,
) : BaseViewModel<ShortcutEditorViewModel.InitData, ShortcutEditorViewState>(application) {

    private val isSaving = MutableStateFlow(false)

    private var isFinishing = false

    private lateinit var shortcut: Shortcut
    private lateinit var headers: List<RequestHeader>
    private lateinit var parameters: List<RequestParameter>
    private lateinit var oldShortcut: Shortcut
    private lateinit var oldHeaders: List<RequestHeader>
    private lateinit var oldParameters: List<RequestParameter>

    private val shortcutId: ShortcutId?
        get() = initData.shortcutId

    override suspend fun initialize(data: InitData): ShortcutEditorViewState {
        logInfo("Shortcut editor opened (${data.shortcutId})")
        sessionInfoStore.editingShortcutId = data.shortcutId
        sessionInfoStore.editingShortcutCategoryId = data.categoryId

        when {
            data.recoveryMode -> Unit
            data.shortcutId == null -> {
                temporaryShortcutRepository.createNewTemporaryShortcut(
                    initialIcon = Icons.getRandomInitialIcon(context),
                    executionType = initData.executionType ?: ShortcutExecutionType.HTTP,
                    categoryId = data.categoryId,
                )
            }
            else -> try {
                shortcutRepository.createTemporaryShortcutFromShortcut(data.shortcutId)
            } catch (_: NoSuchElementException) {
                terminateInitialization()
            }
        }
        data.curlCommandId
            ?.let {
                navigationArgStore.takeArg(it) as CurlCommand?
            }
            ?.let { curlCommand ->
                temporaryShortcutRepository.importFromCurl(curlCommand)
            }

        val shortcutFlow = temporaryShortcutRepository.observeTemporaryShortcut()
        this.shortcut = shortcutFlow.awaitNonNull()
        oldShortcut = this.shortcut

        val headersFlow = requestHeaderRepository.observeRequestHeaders(TEMPORARY_ID)
        this.headers = headersFlow.first()
        oldHeaders = this.headers

        val parametersFlow = requestParameterRepository.observeRequestParameters(TEMPORARY_ID)
        this.parameters = parametersFlow.first()
        oldParameters = this.parameters

        viewModelScope.launch {
            isSaving.drop(1).collect { value ->
                updateViewState {
                    copy(isInputDisabled = value)
                }
            }
        }

        viewModelScope.launch {
            shortcutFlow.first { it == null }
            if (!isFinishing && !isSaving.value) {
                closeScreen()
            }
        }

        viewModelScope.launch {
            combine(shortcutFlow.filterNotNull(), headersFlow, parametersFlow, isSaving) { shortcut, headers, parameters, isSaving ->
                this@ShortcutEditorViewModel.shortcut = shortcut
                this@ShortcutEditorViewModel.headers = headers
                this@ShortcutEditorViewModel.parameters = parameters
                if (!isSaving) {
                    updateViewState {
                        copy(
                            toolbarSubtitle = getToolbarSubtitle(),
                            shortcutExecutionType = shortcut.executionType,
                            shortcutIcon = shortcut.icon,
                            shortcutName = shortcut.name,
                            shortcutDescription = shortcut.description,
                            isExecutable = canExecute(),
                            hasChanges = hasChanges(),
                            requestBodyButtonEnabled = shortcut.allowsBody(),
                            basicSettingsSubtitle = getBasicSettingsSubtitle(),
                            headersSubtitle = getHeadersSubtitle(),
                            requestBodySubtitle = getRequestBodySubtitle(),
                            mqttMessagesSubtitle = getMqttMessagesSubtitle(),
                            authenticationSettingsSubtitle = getAuthenticationSubtitle(),
                            scriptingSubtitle = getScriptingSubtitle(),
                            triggerShortcutsSubtitle = getTriggerShortcutsSubtitle(),
                        )
                    }
                }
            }
                .collect()
        }
        return ShortcutEditorViewState(
            shortcutExecutionType = shortcut.executionType,
            toolbarSubtitle = getToolbarSubtitle(),
            shortcutIcon = shortcut.icon,
            shortcutName = shortcut.name,
            shortcutDescription = shortcut.description,
            isExecutable = canExecute(),
            hasChanges = hasChanges(),
            requestBodyButtonEnabled = shortcut.allowsBody(),
            basicSettingsSubtitle = getBasicSettingsSubtitle(),
            headersSubtitle = getHeadersSubtitle(),
            requestBodySubtitle = getRequestBodySubtitle(),
            mqttMessagesSubtitle = getMqttMessagesSubtitle(),
            authenticationSettingsSubtitle = getAuthenticationSubtitle(),
            scriptingSubtitle = getScriptingSubtitle(),
            triggerShortcutsSubtitle = getTriggerShortcutsSubtitle(),
        )
    }

    private fun hasChanges() =
        initData.recoveryMode || initData.curlCommandId != null || shortcut != oldShortcut || headers != oldHeaders || parameters != oldParameters

    private fun canExecute() =
        when (shortcut.executionType) {
            ShortcutExecutionType.HTTP -> isAcceptableHttpUrl(shortcut.url)
            ShortcutExecutionType.BROWSER -> isAcceptableUrl(shortcut.url)
            ShortcutExecutionType.SCRIPTING,
            ShortcutExecutionType.TRIGGER,
            -> shortcut.codeOnPrepare.isNotEmpty()
            ShortcutExecutionType.MQTT -> hasUrl()
            ShortcutExecutionType.WAKE_ON_LAN -> shortcut.wolMacAddress.isNotEmpty()
        }

    private fun getToolbarSubtitle() =
        when (shortcut.executionType) {
            ShortcutExecutionType.BROWSER -> StringResLocalizable(R.string.subtitle_editor_toolbar_browser_shortcut)
            ShortcutExecutionType.SCRIPTING -> StringResLocalizable(R.string.subtitle_editor_toolbar_scripting_shortcut)
            ShortcutExecutionType.TRIGGER -> StringResLocalizable(R.string.subtitle_editor_toolbar_trigger_shortcut)
            ShortcutExecutionType.MQTT -> StringResLocalizable(R.string.subtitle_editor_toolbar_mqtt_shortcut)
            ShortcutExecutionType.WAKE_ON_LAN -> StringResLocalizable(R.string.subtitle_editor_toolbar_wol_shortcut)
            ShortcutExecutionType.HTTP -> null
        }

    private fun getBasicSettingsSubtitle(): Localizable =
        when (shortcut.executionType) {
            ShortcutExecutionType.HTTP,
            -> {
                if (!hasUrl()) {
                    StringResLocalizable(R.string.subtitle_basic_request_settings_prompt)
                } else {
                    StringResLocalizable(
                        R.string.subtitle_basic_request_settings_pattern,
                        shortcut.method.method,
                        shortcut.url,
                    )
                }
            }
            ShortcutExecutionType.BROWSER -> {
                if (!hasUrl()) {
                    StringResLocalizable(R.string.subtitle_basic_request_settings_url_only_prompt)
                } else {
                    shortcut.url.toLocalizable()
                }
            }
            ShortcutExecutionType.MQTT -> if (!hasUrl()) {
                StringResLocalizable(R.string.subtitle_basic_request_settings_prompt_for_mqtt)
            } else {
                shortcut.url.toLocalizable()
            }
            ShortcutExecutionType.WAKE_ON_LAN -> if (shortcut.wolMacAddress.isEmpty()) {
                StringResLocalizable(R.string.subtitle_basic_request_settings_prompt_for_wol)
            } else {
                shortcut.wolMacAddress.toLocalizable()
            }
            ShortcutExecutionType.SCRIPTING,
            ShortcutExecutionType.TRIGGER,
            -> Localizable.EMPTY
        }

    private fun hasUrl() =
        shortcut.url.let { it.isNotEmpty() && it != "http://" && it != "https://" && it != "tcp://" }

    private fun getHeadersSubtitle(): Localizable {
        val count = headers.size
        return if (count == 0) {
            StringResLocalizable(R.string.subtitle_request_headers_none)
        } else {
            QuantityStringLocalizable(R.plurals.subtitle_request_headers_pattern, count)
        }
    }

    private fun getRequestBodySubtitle(): Localizable =
        if (shortcut.allowsBody()) {
            when (shortcut.requestBodyType) {
                RequestBodyType.FORM_DATA,
                RequestBodyType.X_WWW_FORM_URLENCODE,
                -> {
                    val count = parameters.size
                    if (count == 0) {
                        StringResLocalizable(R.string.subtitle_request_body_params_none)
                    } else {
                        QuantityStringLocalizable(R.plurals.subtitle_request_body_params_pattern, count)
                    }
                }
                RequestBodyType.FILE -> {
                    if (shortcut.fileUploadType == FileUploadType.CAMERA) {
                        StringResLocalizable(R.string.subtitle_request_body_image)
                    } else {
                        StringResLocalizable(R.string.subtitle_request_body_file)
                    }
                }
                RequestBodyType.CUSTOM_TEXT -> if (shortcut.bodyContent.isBlank()) {
                    StringResLocalizable(R.string.subtitle_request_body_none)
                } else {
                    StringResLocalizable(
                        R.string.subtitle_request_body_custom,
                        shortcut.contentType
                            .ifEmpty { Shortcut.DEFAULT_CONTENT_TYPE },
                    )
                }
            }
        } else {
            StringResLocalizable(R.string.subtitle_request_body_not_available, shortcut.method.method)
        }

    private fun getMqttMessagesSubtitle(): Localizable =
        if (shortcut.executionType == ShortcutExecutionType.MQTT) {
            QuantityStringLocalizable(
                R.plurals.subtitle_mqtt_messages,
                MqttUtil.countMessagesInBody(shortcut.bodyContent),
            )
        } else {
            Localizable.EMPTY
        }

    private fun getAuthenticationSubtitle(): Localizable =
        if (shortcut.executionType == ShortcutExecutionType.MQTT) {
            StringResLocalizable(
                if (shortcut.clientCertParams != null && shortcut.securityPolicy != SecurityPolicy.AcceptAll) {
                    R.string.subtitle_authentication_client_cert
                } else if (shortcut.authUsername.isEmpty() && shortcut.authPassword.isEmpty()) {
                    R.string.subtitle_authentication_none
                } else {
                    R.string.subtitle_authentication_username_and_password_set
                },
            )
        } else {
            StringResLocalizable(
                when (shortcut.authenticationType) {
                    ShortcutAuthenticationType.BASIC -> R.string.subtitle_authentication_basic
                    ShortcutAuthenticationType.DIGEST -> R.string.subtitle_authentication_digest
                    ShortcutAuthenticationType.BEARER -> R.string.subtitle_authentication_bearer
                    null -> if (shortcut.clientCertParams != null && shortcut.securityPolicy != SecurityPolicy.AcceptAll) {
                        R.string.subtitle_authentication_client_cert
                    } else {
                        R.string.subtitle_authentication_none
                    }
                },
            )
        }

    private fun getScriptingSubtitle(): Localizable =
        StringResLocalizable(
            when (shortcut.executionType) {
                ShortcutExecutionType.SCRIPTING -> R.string.label_scripting_scripting_shortcuts_subtitle
                ShortcutExecutionType.BROWSER,
                ShortcutExecutionType.MQTT,
                ShortcutExecutionType.WAKE_ON_LAN,
                -> R.string.label_scripting_browser_shortcuts_subtitle
                ShortcutExecutionType.HTTP,
                ShortcutExecutionType.TRIGGER,
                -> R.string.label_scripting_subtitle
            },
        )

    private fun getTriggerShortcutsSubtitle(): Localizable {
        if (!shortcut.executionType.usesTriggerShortcuts) {
            return Localizable.EMPTY
        }
        val count = TriggerShortcutManager.getTriggeredShortcutIdsFromCode(shortcut.codeOnPrepare).size
        return if (count == 0) {
            StringResLocalizable(R.string.label_trigger_shortcuts_subtitle_none)
        } else {
            QuantityStringLocalizable(R.plurals.label_trigger_shortcuts_subtitle, count)
        }
    }

    fun onShortcutIconChanged(icon: ShortcutIcon) = runAction {
        skipIfBusy()
        updateViewState {
            copy(
                dialogState = null,
                shortcutIcon = icon,
            )
        }
        withProgressTracking {
            temporaryShortcutRepository.setIcon(icon)
        }
    }

    fun onShortcutNameChanged(name: String) = runAction {
        skipIfBusy()
        updateViewState {
            copy(shortcutName = name)
        }
        withProgressTracking {
            temporaryShortcutRepository.setName(name)
        }
    }

    fun onShortcutDescriptionChanged(description: String) = runAction {
        skipIfBusy()
        updateViewState {
            copy(shortcutDescription = description)
        }
        withProgressTracking {
            temporaryShortcutRepository.setDescription(description)
        }
    }

    fun onTestButtonClicked() = runAction {
        skipIfBusy()
        if (!viewState.isExecutable) {
            skipAction()
        }
        logInfo("Test button clicked")
        waitForOperationsToFinish()
        executionStarter.execute(
            shortcutId = TEMPORARY_ID,
            trigger = ShortcutTriggerType.TEST_IN_EDITOR,
        )
    }

    fun onSaveButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Save button clicked")
        if (!viewState.hasChanges) {
            skipAction()
        }
        if (shortcut.executionType.usesResponse && shortcutId == null && !deviceLocalPreferences.isAwareOfResponseHandling) {
            deviceLocalPreferences.isAwareOfResponseHandling = true
            updateDialogState(ShortcutEditorDialogState.ResponseHandlingWarning)
            skipAction()
        }
        isSaving.value = true
        waitForOperationsToFinish()
        trySave()
    }

    private suspend fun ViewModelScope<*>.trySave() {
        if (shortcut.name.isBlank()) {
            showSnackbar(R.string.validation_name_not_empty, long = true)
            emitEvent(ShortcutEditorEvent.FocusNameInputField)
            isSaving.value = false
            return
        }
        when (shortcut.executionType) {
            ShortcutExecutionType.HTTP -> if (!isAcceptableHttpUrl(shortcut.url)) {
                showSnackbar(R.string.validation_url_invalid, long = true)
                isSaving.value = false
                return
            }
            ShortcutExecutionType.BROWSER -> if (!isAcceptableUrl(shortcut.url)) {
                showSnackbar(R.string.validation_url_invalid, long = true)
                isSaving.value = false
                return
            }
            ShortcutExecutionType.MQTT -> if (!hasUrl()) {
                showSnackbar(R.string.validation_mqtt_server_url_invalid, long = true)
                isSaving.value = false
                return
            }
            ShortcutExecutionType.WAKE_ON_LAN -> if (shortcut.wolMacAddress.isEmpty()) {
                showSnackbar(R.string.validation_mac_address_invalid, long = true)
                isSaving.value = false
                return
            }
            ShortcutExecutionType.SCRIPTING,
            ShortcutExecutionType.TRIGGER,
            -> Unit
        }

        save()
    }

    private suspend fun ViewModelScope<*>.save() {
        val isNewShortcut = shortcutId == null
        logInfo("Beginning saving changes to shortcut (isNew = $isNewShortcut)")
        val shortcutId = shortcutId ?: newUUID()

        try {
            withProgressTracking {
                shortcutRepository.copyTemporaryShortcutToShortcut(shortcutId)
                temporaryShortcutRepository.deleteTemporaryShortcut()
            }
            onSaveSuccessful(shortcutId)
        } catch (e: Exception) {
            isSaving.value = false
            throw e
        }
    }

    private suspend fun ViewModelScope<*>.onSaveSuccessful(shortcutId: ShortcutId) {
        logInfo("Shortcut saved successfully ($shortcutId)")
        isFinishing = true
        waitForOperationsToFinish()
        shortcutUpdateWorkerStarter.invoke(shortcutId)
        syncScheduler.syncSoonOnChangesIfNeeded()
        closeScreen(
            result = if (this@ShortcutEditorViewModel.shortcutId == null) {
                NavigationDestination.ShortcutEditor.ShortcutCreatedResult(shortcutId)
            } else {
                NavigationDestination.ShortcutEditor.ShortcutEditedResult(shortcutId)
            },
        )
    }

    fun onBackPressed() = runAction {
        skipIfBusy()
        waitForOperationsToFinish()
        if (hasChanges()) {
            showDiscardDialog()
        } else {
            onDiscardDialogConfirmed(hadChanges = false)
        }
    }

    private suspend fun showDiscardDialog() {
        updateDialogState(ShortcutEditorDialogState.DiscardWarning)
    }

    fun onDiscardDialogConfirmed(hadChanges: Boolean = true) = runAction {
        updateDialogState(null)
        logInfo("Beginning discarding changes to shortcut")
        isFinishing = true
        withProgressTracking {
            temporaryShortcutRepository.deleteTemporaryShortcut()
        }
        logInfo("Changes to shortcut discarded")
        waitForOperationsToFinish()
        closeScreen(result = if (hadChanges) NavigationDestination.RESULT_CHANGES_DISCARDED else null)
    }

    fun onBasicRequestSettingsButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Basic request settings button clicked")
        navigate(NavigationDestination.ShortcutEditorBasicRequestSettings)
    }

    fun onHeadersButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Headers settings button clicked")
        navigate(NavigationDestination.ShortcutEditorRequestHeaders)
    }

    fun onRequestBodyButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Request body settings button clicked")
        navigate(NavigationDestination.ShortcutEditorRequestBody)
    }

    fun onMqttMessagesButtonClicked() = runAction {
        skipIfBusy()
        logInfo("MQTT messages button clicked")
        navigate(NavigationDestination.ShortcutEditorMqttMessages)
    }

    fun onAuthenticationButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Authentication settings button clicked")
        navigate(NavigationDestination.ShortcutEditorAuthentication)
    }

    fun onResponseHandlingButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Response handling button clicked")
        deviceLocalPreferences.isAwareOfResponseHandling = true
        navigate(NavigationDestination.ShortcutEditorResponse)
    }

    fun onScriptingButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Scripting button clicked")
        navigate(NavigationDestination.ShortcutEditorScripting.buildRequest(shortcutId))
    }

    fun onTriggerShortcutsButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Trigger shortcuts button clicked")
        navigate(NavigationDestination.ShortcutEditorTriggerShortcuts.buildRequest(shortcutId))
    }

    fun onExecutionSettingsButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Execution settings button clicked")
        navigate(NavigationDestination.ShortcutEditorExecutionSettings)
    }

    fun onAdvancedSettingsButtonClicked() = runAction {
        skipIfBusy()
        logInfo("Advanced settings button clicked")
        navigate(NavigationDestination.ShortcutEditorAdvancedSettings)
    }

    fun onIconClicked() = runAction {
        skipIfBusy()
        logInfo("Icon clicked")
        showIconDialog()
    }

    private fun showIconDialog() = runAction {
        updateDialogState(
            ShortcutEditorDialogState.PickIcon(
                currentIcon = viewState.shortcutIcon as? ShortcutIcon.BuiltInIcon,
                suggestionBase = viewState.shortcutName,
                includeFaviconOption = isAcceptableHttpUrl(shortcut.url),
                includeChangeColorOption = viewState.shortcutIcon.isUsableAsSilhouette,
            ),
        )
    }

    fun onShortcutIconLongClicked() = runAction {
        skipIfBusy()
        logInfo("Icon long clicked")
        if (!viewState.shortcutIcon.isUsableAsSilhouette) {
            showIconDialog()
            return@runAction
        }
        updateDialogState(
            ShortcutEditorDialogState.PickIconColor(
                currentIcon = viewState.shortcutIcon,
            ),
        )
    }

    fun onIconColorSelected(color: Int) = runAction {
        val newIcon = when (val currentIcon = viewState.shortcutIcon) {
            is ShortcutIcon.BuiltInIcon -> currentIcon.withTint(color)
            is ShortcutIcon.CustomIcon -> currentIcon.withTint(color)
            else -> currentIcon
        }
        updateViewState {
            copy(
                dialogState = null,
                shortcutIcon = newIcon,
            )
        }
        withProgressTracking {
            temporaryShortcutRepository.setIcon(newIcon)
        }
    }

    fun onRecolorSelected() = runAction {
        skipIfBusy()
        logInfo("Change icon color clicked")
        if (viewState.shortcutIcon.isUsableAsSilhouette) {
            updateDialogState(
                ShortcutEditorDialogState.PickIconColor(
                    currentIcon = viewState.shortcutIcon,
                ),
            )
        }
    }

    fun onFetchFaviconOptionSelected() = runAction {
        skipIfBusy()
        logInfo("Fetching favicon")
        updateViewState {
            copy(
                iconLoading = true,
                dialogState = null,
            )
        }
        try {
            val globalVariables = globalVariableRepository.getGlobalVariables()
            val icon = fetchFavicon(shortcut.url, globalVariables, dialogHandler)
            if (icon != null) {
                onShortcutIconChanged(icon)
            } else {
                showSnackbar(R.string.error_failed_to_fetch_favicon)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleUnexpectedError(e)
        } finally {
            updateViewState {
                copy(iconLoading = false)
            }
        }
    }

    fun onDismissDialog() = runAction {
        updateDialogState(null)
    }

    private suspend fun updateDialogState(dialogState: ShortcutEditorDialogState?) {
        updateViewState {
            copy(dialogState = dialogState)
        }
    }

    val executeDialogState: StateFlow<ExecuteDialogState<*>?>
        get() = dialogHandler.dialogState

    fun onExecuteDialogDismissed() {
        dialogHandler.onDialogDismissed()
    }

    fun onExecuteDialogResult(result: Any) {
        logInfo("ShortcutEditorViewModel dialog result received")
        dialogHandler.onDialogResult(result)
    }

    private fun ViewModelScope<*>.skipIfBusy() {
        if (isSaving.value || isFinishing) {
            skipAction()
        }
    }

    fun onMaterialDesignIconOptionSelected() = runAction {
        updateDialogState(null)
        navigate(NavigationDestination.IconPicker.buildRequest(materialDesignIcon = true))
    }

    fun onCustomIconOptionSelected() = runAction {
        updateDialogState(null)
        navigate(NavigationDestination.IconPicker.buildRequest())
    }

    data class InitData(
        val categoryId: CategoryId,
        val shortcutId: ShortcutId?,
        val curlCommandId: NavigationArgStore.ArgStoreId?,
        val executionType: ShortcutExecutionType?,
        val recoveryMode: Boolean,
    )
}
