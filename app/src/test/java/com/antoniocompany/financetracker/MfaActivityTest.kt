package com.antoniocompany.financetracker

import android.content.Context
import android.content.DialogInterface
import androidx.test.core.app.ApplicationProvider
import com.antoniocompany.financetracker.data.ApiClient
import com.antoniocompany.financetracker.data.FakeApi
import com.antoniocompany.financetracker.data.SessionStore
import com.antoniocompany.financetracker.data.httpError
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Pantalla de Seguridad: "Cerrar sesion en todos los dispositivos" y la cuenta demo. */
@RunWith(RobolectricTestRunner::class)
class MfaActivityTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Cuenta las llamadas a revokeSessions y falla con [error] si lo hay. */
    private class Api(val error: Exception? = null) : FakeApi() {
        var revokes = 0

        override suspend fun revokeSessions() {
            revokes++
            error?.let { throw it }
        }
    }

    @After
    fun tearDown() {
        ApiClient.replaceForTests(null)
        SessionStore(context).clear()
    }

    private fun launch(email: String, api: FakeApi = Api()): MfaActivity {
        SessionStore(context).apply {
            token = "jwt-123"
            this.email = email
        }
        ApiClient.replaceForTests(api)
        return Robolectric.buildActivity(MfaActivity::class.java).setup().get().also { idle() }
    }

    @Test
    fun `the demo account does not offer signing out of all devices`() {
        val activity = launch(SessionStore.DEMO_EMAIL)

        assertFalse(activity.isShown(R.id.signOutEverywhereButton))
        assertTrue(activity.isShown(R.id.sessionsDemoText))
    }

    @Test
    fun `any other account still signs out of all devices`() {
        val api = Api()
        val activity = launch("ana@test.com", api)

        assertTrue(activity.isShown(R.id.signOutEverywhereButton))
        assertFalse(activity.isShown(R.id.sessionsDemoText))

        activity.click(R.id.signOutEverywhereButton)
        openDialog()!!.click(DialogInterface.BUTTON_POSITIVE)

        assertEquals(1, api.revokes)
        assertEquals(LoginActivity::class.java.name, activity.startedActivity())
    }

    @Test
    fun `a demo_account 403 explains that the demo is shared`() {
        val api = Api(error = httpError(403, "demo_account"))
        val activity = launch("ana@test.com", api)

        activity.click(R.id.signOutEverywhereButton)
        openDialog()!!.click(DialogInterface.BUTTON_POSITIVE)

        assertEquals(context.getString(R.string.error_demo_sessions), activity.textOf(R.id.errorText))
    }
}
