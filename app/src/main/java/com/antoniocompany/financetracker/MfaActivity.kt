package com.antoniocompany.financetracker

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.antoniocompany.financetracker.data.ApiClient
import com.antoniocompany.financetracker.data.SessionStore
import com.antoniocompany.financetracker.data.TrustedDeviceStore
import com.antoniocompany.financetracker.data.apiErrorCode
import com.antoniocompany.financetracker.data.model.ChangePasswordRequest
import com.antoniocompany.financetracker.data.model.MfaCodeRequest
import com.antoniocompany.financetracker.databinding.ActivityMfaBinding
import com.antoniocompany.financetracker.databinding.DialogChangePasswordBinding
import com.antoniocompany.financetracker.ui.bind
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.io.IOException

/**
 * Activar o desactivar la verificacion en dos pasos.
 *
 * Activarla: la API genera el secreto, se lleva a la app autenticadora (con el
 * enlace otpauth:// o copiando la clave) y se confirma con el primer codigo.
 * Entonces llegan los codigos de recuperacion, que solo se ven esa vez.
 */
class MfaActivity : BaseActivity() {

    private lateinit var binding: ActivityMfaBinding
    private lateinit var session: SessionStore

    private enum class Mode { IDLE, CONFIRM, DISABLE, CODES }

    private var mode = Mode.IDLE
    private var otpAuthUri: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        session = SessionStore(this)
        binding = ActivityMfaBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.topBar.bind(this)

        binding.actionButton.setOnClickListener {
            if (session.mfaEnabled) show(Mode.DISABLE) else startSetup()
        }
        binding.openAppButton.setOnClickListener { openAuthenticator() }
        binding.copySecretButton.setOnClickListener {
            copySensitive(binding.secretText.text.toString())
        }
        binding.confirmButton.setOnClickListener {
            if (mode == Mode.DISABLE) disable() else confirm()
        }
        binding.cancelButton.setOnClickListener { show(Mode.IDLE) }
        binding.copyCodesButton.setOnClickListener {
            copySensitive(binding.recoveryCodesText.text.toString())
        }
        binding.doneButton.setOnClickListener { show(Mode.IDLE) }
        binding.forgetDevicesButton.setOnClickListener { forgetDevices() }
        binding.signOutEverywhereButton.setOnClickListener { confirmSignOutEverywhere() }
        binding.changePasswordButton.setOnClickListener { showChangePassword() }

        show(Mode.IDLE)
    }

    private fun show(newMode: Mode) {
        mode = newMode
        val enabled = session.mfaEnabled

        binding.statusText.setText(if (enabled) R.string.mfa_status_on else R.string.mfa_status_off)
        binding.actionButton.setText(if (enabled) R.string.mfa_disable else R.string.mfa_enable)
        // Sin contraseña propia (Google, demo) no se puede activar el MFA ni
        // cambiar la contraseña: se explica en lugar de ofrecer el boton. Si el
        // MFA ya estaba activo (cuenta vinculada despues), si se puede desactivar.
        val hasPassword = session.hasPassword
        val canUseAction = enabled || hasPassword
        binding.actionButton.visibility = if (newMode == Mode.IDLE && canUseAction) View.VISIBLE else View.GONE
        binding.mfaUnavailableText.visibility = if (newMode == Mode.IDLE && !canUseAction) View.VISIBLE else View.GONE
        binding.passwordDescriptionText.setText(
            if (hasPassword) R.string.password_description else R.string.error_password_not_available
        )
        binding.changePasswordButton.visibility = if (hasPassword) View.VISIBLE else View.GONE
        binding.devicesGroup.visibility = if (newMode == Mode.IDLE && enabled) View.VISIBLE else View.GONE
        binding.sessionsGroup.visibility = if (newMode == Mode.IDLE) View.VISIBLE else View.GONE
        // La demo es compartida: cerrar sus sesiones echaria a todos los que la
        // estan probando, y la API lo rechaza. Se explica en lugar del boton.
        val demo = session.isDemo
        binding.sessionsHelpText.visibility = if (demo) View.GONE else View.VISIBLE
        binding.signOutEverywhereButton.visibility = if (demo) View.GONE else View.VISIBLE
        binding.sessionsDemoText.visibility = if (demo) View.VISIBLE else View.GONE
        binding.passwordGroup.visibility = if (newMode == Mode.IDLE) View.VISIBLE else View.GONE

        binding.setupGroup.visibility = if (newMode == Mode.CONFIRM) View.VISIBLE else View.GONE
        binding.codeGroup.visibility =
            if (newMode == Mode.CONFIRM || newMode == Mode.DISABLE) View.VISIBLE else View.GONE
        binding.codesGroup.visibility = if (newMode == Mode.CODES) View.VISIBLE else View.GONE

        binding.codeHelpText.setText(
            if (newMode == Mode.DISABLE) R.string.mfa_disable_help else R.string.mfa_confirm_help
        )
        binding.confirmButton.setText(
            if (newMode == Mode.DISABLE) R.string.mfa_disable else R.string.mfa_confirm
        )

        if (newMode != Mode.CODES) binding.recoveryCodesText.text = ""
        if (newMode == Mode.IDLE) {
            binding.secretText.text = ""
            otpAuthUri = null
        }
        binding.codeInput.setText("")
        binding.codeLayout.error = null
        showError(null)
    }

    private fun startSetup() = call {
        val setup = ApiClient.get(this).setupMfa()
        otpAuthUri = setup.otpAuthUri
        show(Mode.CONFIRM)
        // En grupos de 4 para copiarla a mano sin perderse.
        binding.secretText.text = setup.secret.chunked(4).joinToString(" ")
    }

    private fun confirm() {
        val code = binding.codeInput.text?.toString()?.trim().orEmpty()
        if (code.length != 6) return

        call {
            val result = ApiClient.get(this).confirmMfa(MfaCodeRequest(code))
            session.mfaEnabled = true
            show(Mode.CODES)
            binding.recoveryCodesText.text = result.recoveryCodes.joinToString("\n")
        }
    }

    private fun disable() {
        val code = binding.codeInput.text?.toString()?.trim().orEmpty()
        if (code.length != 6) return

        call {
            ApiClient.get(this).disableMfa(MfaCodeRequest(code))
            session.mfaEnabled = false
            // La API ya ha olvidado los dispositivos: el token guardado no sirve.
            TrustedDeviceStore(this).token = null
            show(Mode.IDLE)
        }
    }

    /** "Olvidar todos los dispositivos": el siguiente acceso pedira el codigo en todos. */
    private fun forgetDevices() = call {
        ApiClient.get(this).forgetDevices()
        TrustedDeviceStore(this).token = null
        Toast.makeText(this, R.string.mfa_devices_forgotten, Toast.LENGTH_LONG).show()
    }

    /**
     * Dialogo de cambio de contraseña. El boton "Guardar" se gestiona a mano
     * para que un error (contraseña actual mal, demasiado corta...) no cierre
     * el dialogo y se pueda corregir.
     */
    private fun showChangePassword() {
        val form = DialogChangePasswordBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.password_change)
            .setView(form.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.password_save, null)
            .show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val current = form.currentInput.text?.toString().orEmpty()
            val next = form.newInput.text?.toString().orEmpty()
            val confirmation = form.confirmInput.text?.toString().orEmpty()

            form.currentLayout.error = null
            form.newLayout.error = null
            form.confirmLayout.error = null
            showDialogError(form, null)

            // Las mismas comprobaciones que el registro, antes de llamar a la API.
            when {
                current.isEmpty() -> { form.currentLayout.error = getString(R.string.error_invalid_current_password) }
                next.length < 12 -> { form.newLayout.error = getString(R.string.error_password_too_short) }
                next != confirmation -> { form.confirmLayout.error = getString(R.string.error_passwords_dont_match) }
                else -> changePassword(dialog, form, current, next)
            }
        }
    }

    private fun changePassword(dialog: AlertDialog, form: DialogChangePasswordBinding, current: String, next: String) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false

        lifecycleScope.launch {
            try {
                val response = ApiClient.get(this@MfaActivity)
                    .changePassword(ChangePasswordRequest(current, next))
                // La API ha cerrado todas las sesiones: este movil sigue dentro
                // con el token nuevo.
                session.token = response.token
                dialog.dismiss()
                Toast.makeText(this@MfaActivity, R.string.password_changed, Toast.LENGTH_LONG).show()
            } catch (error: HttpException) {
                // Un 401 lo gestiona ApiClient (acceso). Los errores del cambio son 400.
                if (error.code() == 401) return@launch
                when (error.apiErrorCode()) {
                    "invalid_current_password" -> {
                        form.currentLayout.error = getString(R.string.error_invalid_current_password)
                    }
                    "password_unchanged" -> { form.newLayout.error = getString(R.string.error_password_unchanged) }
                    "password_breached" -> { form.newLayout.error = getString(R.string.error_password_breached) }
                    "password_not_available" -> showDialogError(form, getString(R.string.error_password_not_available))
                    else -> showDialogError(
                        form,
                        getString(if (error.code() == 429) R.string.error_too_many_requests else R.string.error_server)
                    )
                }
            } catch (error: IOException) {
                showDialogError(form, getString(R.string.error_network))
            } finally {
                if (dialog.isShowing) dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
            }
        }
    }

    private fun showDialogError(form: DialogChangePasswordBinding, message: String?) {
        form.dialogErrorText.text = message.orEmpty()
        form.dialogErrorText.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    private fun confirmSignOutEverywhere() {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.sign_out_everywhere_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sign_out_everywhere) { _, _ -> signOutEverywhere() }
            .show()
    }

    /**
     * La API invalida todos los JWT de la cuenta, tambien el de este movil, asi
     * que aqui se cierra la sesion como con "Salir". El dispositivo de confianza
     * del MFA se conserva: eso es "Olvidar todos los dispositivos".
     */
    private fun signOutEverywhere() = call {
        ApiClient.get(this).revokeSessions()
        session.clear()
        startActivity(
            Intent(this, LoginActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    /** Las apps autenticadoras (Google, Microsoft...) abren los enlaces otpauth://. */
    private fun openAuthenticator() {
        val uri = otpAuthUri ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.mfa_no_app, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Copia al portapapeles marcandolo como sensible: en Android 13+ el aviso
     * de "copiado" no muestra el contenido.
     */
    private fun copySensitive(text: String) {
        val clip = ClipData.newPlainText(getString(R.string.mfa_title), text.replace(" ", ""))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.mfa_copied, Toast.LENGTH_SHORT).show()
        }
    }

    /** Ejecuta la llamada mostrando la carga y traduciendo los errores de la API. */
    private fun call(block: suspend () -> Unit) {
        showError(null)
        binding.codeLayout.error = null
        setLoading(true)

        lifecycleScope.launch {
            try {
                block()
            } catch (error: HttpException) {
                // Sesion caducada o cerrada desde otro dispositivo: ApiClient ya
                // la ha borrado y ha abierto el acceso.
                if (error.code() == 401) return@launch
                describe(error)
            } catch (error: IOException) {
                showError(getString(R.string.error_network))
            } finally {
                setLoading(false)
            }
        }
    }

    private fun describe(error: HttpException) {
        when (error.apiErrorCode()) {
            "invalid_mfa_code" -> binding.codeLayout.error = getString(R.string.error_mfa_invalid_code)
            "mfa_not_available" -> showError(getString(R.string.error_mfa_not_available))
            "demo_account" -> showError(getString(R.string.error_demo_sessions))
            "mfa_already_enabled" -> {
                // La sesion se guardo antes de activarlo (en otro dispositivo).
                session.mfaEnabled = true
                show(Mode.IDLE)
            }
            "mfa_not_enabled" -> {
                session.mfaEnabled = false
                show(Mode.IDLE)
            }
            else -> showError(
                getString(if (error.code() == 429) R.string.error_too_many_requests else R.string.error_server)
            )
        }
    }

    private fun setLoading(loading: Boolean) {
        binding.progress.visibility = if (loading) View.VISIBLE else View.GONE
        binding.actionButton.isEnabled = !loading
        binding.forgetDevicesButton.isEnabled = !loading
        binding.signOutEverywhereButton.isEnabled = !loading
        binding.changePasswordButton.isEnabled = !loading
        binding.confirmButton.isEnabled = !loading
        binding.cancelButton.isEnabled = !loading
    }

    private fun showError(message: String?) {
        binding.errorText.text = message.orEmpty()
        binding.errorText.visibility = if (message == null) View.GONE else View.VISIBLE
    }
}
