package com.example

import com.example.automation.DeviceProfileCatalog
import com.example.automation.TempMailClient
import com.example.automation.TotpGenerator
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.TelegramChannelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun `totp generates valid 6-digit RFC 6238 code`() {
        val secret = "JBSWY3DPEHPK3PXP"
        assertTrue(TotpGenerator.isValidBase32Secret(secret))
        val code = TotpGenerator.generateTotp(secret, nowMillis = 59_000L)
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
        assertEquals("287082", TotpGenerator.generateTotp("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", nowMillis = 59_000L))
    }

    @Test
    fun `all countries generate numeric national numbers across 20 cycles`() {
        repeat(20) {
            Country2Fa.entries.forEach { country ->
                val phone = country.generatePhone()
                assertTrue("${country.code} generated invalid phone: $phone", phone.length >= 8 && phone.all { it.isDigit() })
            }
        }
    }

    @Test
    fun `telegram channel normalizes links and app uris`() {
        val normalized = TelegramChannelConfig.normalizeTelegramUrl("@rsmarketin")
        assertEquals("https://t.me/rsmarketin", normalized)
        assertEquals("tg://resolve?domain=rsmarketin", TelegramChannelConfig.buildTelegramAppUri(normalized))
    }

    @Test
    fun `runner tab ui state defaults to 4 isolated idle slots`() {
        val tabs = List(4) { idx -> RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}") }
        assertEquals(4, tabs.size)
        assertFalse(tabs.any { it.isRunning })
        assertEquals(AutomationStep.IDLE, tabs.first().currentStep)
    }

    @Test
    fun `direct meta otp flow sits right after confirm check and before 2fa with zero muse or captcha steps`() {
        val steps = AutomationStep.entries
        val confirmMeta3Idx = steps.indexOf(AutomationStep.CLICK_CONTINUE_META3)
        val confirmCheckIdx = steps.indexOf(AutomationStep.CONFIRM_ACCOUNT_CHECK)
        val verifyOtpIdx = steps.indexOf(AutomationStep.VERIFY_META_OTP)
        val open2FaIdx = steps.indexOf(AutomationStep.OPEN_2FA_URL)

        assertTrue(confirmMeta3Idx >= 0)
        assertEquals(confirmMeta3Idx + 1, confirmCheckIdx)
        assertEquals(confirmCheckIdx + 1, verifyOtpIdx)
        assertEquals(verifyOtpIdx + 1, open2FaIdx)

        assertFalse(steps.any { it.key.contains("muse", ignoreCase = true) })
        assertFalse(steps.any { it.key.contains("waitlist", ignoreCase = true) })
        assertTrue(steps.contains(AutomationStep.RELOGIN_CHECKPOINT))
        assertTrue(steps.contains(AutomationStep.MANUAL_CAPTCHA))
    }

    @Test
    fun `tempmail otp extractor parses meta codes and ignores hex or year noise`() {
        val client = TempMailClient()
        assertEquals("503383", client.extractSixDigitCodeFromText("503383 is your Meta confirmation code"))
        assertEquals("482910", client.extractSixDigitCodeFromText("Verification code: 482-910"))
        assertEquals("914205", client.extractSixDigitCodeFromText("Enter OTP 914 205 to confirm your account"))
        assertEquals("736194", client.extractSixDigitCodeFromText("<div style='color:#123456'>Your security code is <b>736194</b></div>"))
        assertNull(client.extractSixDigitCodeFromText("No code here #654321 and year 2026"))
    }

    @Test
    fun `device catalog assigns disjoint rotating profiles across all 4 tabs over 20 rotations`() {
        for (rot in 0 until 20) {
            val profilesAtRot = (0..3).map { tab -> DeviceProfileCatalog.profileFor(tab, rot) }
            assertEquals(4, profilesAtRot.map { it.id }.toSet().size)
            assertEquals(4, profilesAtRot.map { it.model }.toSet().size)
            assertEquals(4, profilesAtRot.map { it.glRenderer }.toSet().size)

            profilesAtRot.forEach { profile ->
                val ua = profile.buildUserAgent("134.0.6998.135")
                assertFalse("UA must omit WebView marker: $ua", ua.contains("; wv"))
                assertTrue(ua.contains(profile.model))
                assertTrue(ua.contains("Chrome/134.0.6998.135"))
                val stealth = profile.buildDocumentStartStealthJs("134.0.6998.135", "134", sessionSeed = rot + 100)
                assertFalse("Platform typo check failed", stealth.contains("Linux armv81"))
                assertFalse("Must not leak chrome.runtime on mobile Chrome", stealth.contains("runtime: {}"))
                assertFalse("Must not return undefined for webdriver", stealth.contains("return undefined"))
                assertTrue(stealth.contains("Navigator.prototype"))
                assertTrue(stealth.contains("Screen.prototype"))
                assertTrue(stealth.contains("Function.prototype"))
                assertTrue(stealth.contains(profile.model))
                assertTrue(stealth.contains("window.__atStealthApplied"))
            }
        }
        val tab0Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(0, rot).id }.toSet()
        val tab1Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(1, rot).id }.toSet()
        val tab2Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(2, rot).id }.toSet()
        val tab3Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(3, rot).id }.toSet()
        assertEquals(7, tab0Pool.size)
        assertEquals(7, tab1Pool.size)
        assertEquals(7, tab2Pool.size)
        assertEquals(7, tab3Pool.size)
        assertTrue((tab0Pool intersect tab1Pool).isEmpty())
        assertTrue((tab2Pool intersect tab3Pool).isEmpty())
    }

    @Test
    fun `random hotmail generator produces valid unique lowercase hotmail addresses`() {
        val generated = (1..40).map { com.example.automation.WebViewAutomationEngine.generateRandomHotmail() }
        generated.forEach { email ->
            assertEquals(email, email.lowercase())
            assertTrue("Expected @hotmail.com suffix: $email", email.endsWith("@hotmail.com"))
            val local = email.substringBefore("@")
            assertTrue("Local part too short: $email", local.length >= 8)
            assertTrue("Invalid email characters: $email", local.all { it.isLetterOrDigit() || it == '.' })
        }
        assertTrue("Expected mostly unique Hotmail addresses", generated.toSet().size >= 38)
    }

    @Test
    fun `captcha solver maps recaptcha prompt labels accurately`() {
        val (traffic, trafficAnyVeh) = com.example.automation.CaptchaSolverEngine.resolveTargetClass(
            "Select all squares with traffic lights"
        )
        assertEquals("traffic_light", traffic)
        assertFalse(trafficAnyVeh)

        val (hydrant, _) = com.example.automation.CaptchaSolverEngine.resolveTargetClass(
            "Select all images with a fire hydrant Click verify once there are none left."
        )
        assertEquals("fire_hydrant", hydrant)

        val (vehicle, isVeh) = com.example.automation.CaptchaSolverEngine.resolveTargetClass(
            "Select all squares with vehicles"
        )
        assertEquals("car", vehicle)
        assertTrue(isVeh)

        val (moto, _) = com.example.automation.CaptchaSolverEngine.resolveTargetClass(
            "Select all images with motorcycles"
        )
        assertEquals("motorcycle", moto)

        val (bus, _) = com.example.automation.CaptchaSolverEngine.resolveTargetClass(
            "Select all images with buses"
        )
        assertEquals("bus", bus)
    }

    @Test
    fun `recaptcha frame bridge builds clean non-enumerable top and subframe scripts`() {
        val js = com.example.automation.RecaptchaFrameBridge.buildDocumentStartBridgeJs()
        assertTrue(js.contains("__atRcBridge"))
        assertTrue(js.contains("enumerable: false"))
        assertTrue(js.contains("capture_bframe"))
        assertTrue(js.contains("click_tiles"))
        assertTrue(js.contains("click_verify"))
        assertTrue(js.contains("click_reload"))
    }
}
