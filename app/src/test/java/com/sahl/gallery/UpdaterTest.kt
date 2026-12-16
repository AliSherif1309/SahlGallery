package com.sahl.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun comparesVersions() {
        assertTrue(Updater.compareVersions("v1.14", "v1.15")!! < 0)
        assertTrue(Updater.compareVersions("v1.14", "v1.14.1")!! < 0)
        assertTrue(Updater.compareVersions("v2.0", "1.99")!! > 0)
        assertEquals(0, Updater.compareVersions("v1.14", "1.14.0"))
        assertEquals(0, Updater.compareVersions("V1.2", "1.2"))
        assertNull(Updater.compareVersions("v1.14-beta", "1.14"))
        assertNull(Updater.compareVersions("", "1.14"))
        assertNull(Updater.compareVersions("1.999999999999999999", "1.14"))
    }

    @Test
    fun parsesReleaseAndSelectsExpectedAsset() {
        val json = """{"tag_name":"v1.15","body":"# Changes\nFaster photo viewer","assets":[
            {"name":"other.apk","browser_download_url":"https://github.com/AliSherif1309/SahlGallery/releases/download/v1.15/other.apk"},
            {"name":"SahlGallery-v1.15.apk","state":"uploaded","browser_download_url":"https://github.com/AliSherif1309/SahlGallery/releases/download/v1.15/SahlGallery-v1.15.apk"}]}"""
        val r = Updater.parseRelease(json)
        assertEquals("v1.15", r.tag)
        assertTrue(r.apk.endsWith("/SahlGallery-v1.15.apk"))
        assertEquals("https://github.com/AliSherif1309/SahlGallery/releases/tag/v1.15", r.page)
        assertEquals("Faster photo viewer", r.notes)
        assertThrows(Exception::class.java) { Updater.parseRelease(json.replace("https://github.com", "http://github.com")) }
        assertThrows(Exception::class.java) { Updater.parseRelease(json.replace("v1.15/SahlGallery-v1.15.apk", "v1.14/SahlGallery-v1.15.apk")) }
        assertThrows(Exception::class.java) { Updater.parseRelease(json.replace("\"tag_name\":\"v1.15\"", "\"tag_name\":\"v1.15\",\"draft\":true")) }
        assertThrows(Exception::class.java) { Updater.parseRelease(json.replace("\"tag_name\":\"v1.15\"", "\"tag_name\":\"v1.15\",\"prerelease\":true")) }
    }

    @Test
    fun rejectsUnsafeAssetAndRedirectUrls() {
        val good = "https://github.com/AliSherif1309/SahlGallery/releases/download/v1.15/SahlGallery-v1.15.apk"
        assertTrue(Updater.validAsset(good))
        for (bad in listOf(
            good.replace("https:", "http:"),
            good.replace("github.com", "github.com.evil.test"),
            good.replace("github.com", "user@github.com"),
            good.replace("SahlGallery/releases", "OtherRepo/releases"),
            "$good?x=1",
            "$good#frag",
            good.replace("v1.15/", "%2e%2e/"),
            good.replace("v1.15/", "../")
        )) {
            assertFalse(bad, Updater.validAsset(bad))
        }

        assertTrue(Updater.allowedRedirect("https://github.com/AliSherif1309/SahlGallery/releases/download/v1.15/SahlGallery-v1.15.apk"))
        assertTrue(Updater.allowedRedirect("https://release-assets.githubusercontent.com/github-production-release-asset/12345/file.apk?sig=abc"))
        for (badRedirect in listOf(
            "http://release-assets.githubusercontent.com/file.apk",
            "https://evil.example.com/file.apk",
            "https://release-assets.githubusercontent.com:8443/file.apk",
            "https://user@release-assets.githubusercontent.com/file.apk",
            "https://release-assets.githubusercontent.com/file.apk#frag"
        )) {
            assertFalse(badRedirect, Updater.allowedRedirect(badRedirect))
        }
    }

    @Test
    fun throttlesAutomaticChecks() {
        val interval = Updater.INTERVAL
        assertTrue(Updater.due(interval, 0))
        assertFalse(Updater.due(interval, 1))
        assertTrue(Updater.due(interval + 1, 1))
        assertTrue(Updater.due(10, 20))
    }
}
