package com.androidremote.domain.legal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Pruebas unitarias Fase D.5.4.1 — Acuerdo de Licencia Obligatorio (EULA):
 * - Primer inicio exige aceptación y bloquea control remoto.
 * - Rechazo mantiene bloqueo y no persiste aceptación.
 * - Aceptación persiste versión local y habilita control remoto.
 * - Inicios posteriores y actualizaciones normales (misma versión EULA) preservan aceptación.
 * - Revisión sustancial de términos (versión superior) vuelve a exigir aceptación expresa.
 * - Existencia y contenido verificado de documentos EULA ES/EN e integración Inno Setup LicenseFile.
 */
class EulaAcceptanceTest {

    private fun resolveProjectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "src/main/assets").exists()) cwd.parentFile else cwd
    }

    @Test
    fun firstLaunchRequiresAcceptanceAndDeclineKeepsRemoteControlBlocked() {
        var persisted = -1
        val manager = EulaAcceptanceManager(
            initialAcceptedVersion = 0,
            currentTermsVersion = 1,
            persistAcceptedVersion = { persisted = it }
        )

        assertTrue(manager.currentState.requiresAcceptance)
        assertFalse(manager.currentState.isAcceptedForCurrentTerms)
        assertFalse(manager.currentState.isRemoteControlAllowed)

        val afterDecline = manager.declineCurrentTerms()
        assertTrue(afterDecline.requiresAcceptance)
        assertFalse(afterDecline.isRemoteControlAllowed)
        assertEquals("Rechazar nunca debe persistir aceptación", -1, persisted)
    }

    @Test
    fun acceptPersistsLocallyAndPreservesAcceptanceAcrossNormalUpdates() {
        var persisted = 0
        val firstRun = EulaAcceptanceManager(
            initialAcceptedVersion = 0,
            currentTermsVersion = 1,
            persistAcceptedVersion = { persisted = it }
        )
        val accepted = firstRun.acceptCurrentTerms()
        assertFalse(accepted.requiresAcceptance)
        assertTrue(accepted.isRemoteControlAllowed)
        assertEquals(1, persisted)

        // Siguiente inicio o actualización ordinaria (misma versión de términos = 1)
        val subsequentRun = EulaAcceptanceManager(
            initialAcceptedVersion = persisted,
            currentTermsVersion = 1
        )
        assertFalse(subsequentRun.currentState.requiresAcceptance)
        assertTrue(subsequentRun.currentState.isRemoteControlAllowed)
    }

    @Test
    fun materiallyRevisedTermsVersionRequiresRenewedAcceptance() {
        val revised = EulaAcceptanceManager(
            initialAcceptedVersion = 1,
            currentTermsVersion = 2
        )
        assertTrue("Cambios sustanciales (v2) deben solicitar nueva aceptación", revised.currentState.requiresAcceptance)
        assertFalse(revised.currentState.isRemoteControlAllowed)
    }

    @Test
    fun localeResolutionAndEulaFilesAndInnoSetupLicenseFileArePresentAndCompliant() {
        assertEquals(EulaAcceptanceManager.ASSET_EULA_ES, EulaAcceptanceManager.resolveAssetPath(Locale("es", "CO")))
        assertEquals(EulaAcceptanceManager.ASSET_EULA_EN, EulaAcceptanceManager.resolveAssetPath(Locale("en", "US")))

        val root = resolveProjectRoot()
        val files = listOf(
            File(root, "docs/legal/EULA-ES.txt"),
            File(root, "docs/legal/EULA-EN.txt"),
            File(root, "app/src/main/assets/legal/eula_es.txt"),
            File(root, "app/src/main/assets/legal/eula_en.txt")
        )
        for (f in files) {
            assertTrue("Debe existir ${f.path}", f.exists() && f.length() > 1000)
            val text = f.readText(Charsets.UTF_8)
            assertTrue("${f.name} debe identificar a Savage Studio", text.contains("Savage Studio"))
            assertTrue("${f.name} debe identificar a Fredy Soto", text.contains("Fredy Soto"))
            assertTrue("${f.name} debe incluir keynexostudio@gmail.com", text.contains("keynexostudio@gmail.com"))
        }

        // Verificar cualificación legal explícita de responsabilidad
        val esText = File(root, "docs/legal/EULA-ES.txt").readText(Charsets.UTF_8)
        assertTrue(esText.contains("En la máxima medida permitida por la ley aplicable"))
        assertTrue(esText.contains("NO excluye ni restringe ninguna responsabilidad que no pueda excluirse legalmente"))

        val enText = File(root, "docs/legal/EULA-EN.txt").readText(Charsets.UTF_8)
        assertTrue(enText.contains("To the maximum extent permitted by applicable law"))
        assertTrue(enText.contains("does NOT exclude or restrict any liability that cannot be excluded under applicable law"))

        // Verificar configuración oficial LicenseFile en Inno Setup
        val iss = File(root, "installer/KeyNexo-Windows-Setup.iss").readText(Charsets.UTF_8)
        assertTrue(iss.contains("LicenseFile=..\\docs\\legal\\EULA-ES.txt"))
        assertTrue(iss.contains("LicenseFile: \"..\\docs\\legal\\EULA-ES.txt\""))
        assertTrue(iss.contains("LicenseFile: \"..\\docs\\legal\\EULA-EN.txt\""))
    }
}
