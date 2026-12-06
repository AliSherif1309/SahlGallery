package com.sahl.gallery

import android.Manifest
import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GalleryToolsHubTest {

    private class FakeSharedPreferences(
        initial: Map<String, Any> = emptyMap()
    ) : SharedPreferences {
        private val store = LinkedHashMap<String, Any>(initial)
        var clearCalled = false
            private set
        var applyCount = 0
            private set

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(store)

        override fun getString(key: String?, defValue: String?): String? =
            (store[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (store[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (store[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (store[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (store[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (store[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = store.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var shouldClear = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                if (key != null) pending[key] = values?.toSet()
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) pending[key] = null
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                shouldClear = true
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                applyCount++
                if (shouldClear) {
                    clearCalled = true
                    store.clear()
                }
                for ((k, v) in pending) {
                    if (v == null) store.remove(k) else store[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun backupRoundTripPreservesAllPrefTypes() {
        val original: Map<String, Any> = mapOf(
            "show_hidden" to true,
            "grid_cols" to 4,
            "photo_sort" to PhotoSort.LARGEST.id,
            "album_sort" to AlbumSort.NAME.id,
            "cleanup_min_bytes" to 52_428_800L,
            "preview_scale" to 1.75f,
            "default_album" to "Family Trips",
            "pinned_albums" to setOf("Camera", "Trips"),
            "excluded_albums" to setOf("WhatsApp Images")
        )

        val json = GalleryBackup.exportToJson(original, exportedAtMs = 1_700_000_000_000L)
        val root = JSONObject(json)
        assertEquals(GalleryBackup.APP_ID, root.getString("appId"))
        assertEquals(GalleryBackup.SCHEMA_VERSION, root.getInt("schemaVersion"))

        val targetPrefs = FakeSharedPreferences()
        val result = GalleryBackup.restoreFromJson(targetPrefs, json)
        assertTrue(result is GalleryBackup.RestoreResult.Success)
        val success = result as GalleryBackup.RestoreResult.Success
        assertEquals(original.size, success.entries.size)

        assertEquals(true, targetPrefs.getBoolean("show_hidden", false))
        assertEquals(4, targetPrefs.getInt("grid_cols", 3))
        assertEquals(PhotoSort.LARGEST.id, targetPrefs.getInt("photo_sort", 0))
        assertEquals(AlbumSort.NAME.id, targetPrefs.getInt("album_sort", 0))
        assertEquals(52_428_800L, targetPrefs.getLong("cleanup_min_bytes", 0L))
        assertEquals(1.75f, targetPrefs.getFloat("preview_scale", 0f), 0.0001f)
        assertEquals("Family Trips", targetPrefs.getString("default_album", ""))
        assertEquals(setOf("Camera", "Trips"), targetPrefs.getStringSet("pinned_albums", mutableSetOf()))
        assertEquals(setOf("WhatsApp Images"), targetPrefs.getStringSet("excluded_albums", mutableSetOf()))
    }

    @Test
    fun backupExcludesVolatileAndDeviceBoundKeysOnExportAndImport() {
        val source: Map<String, Any> = mapOf(
            "grid_cols" to 5,
            "lastUpdateCheck" to 1_700_000_000_000L,
            "notifiedCode" to 42,
            "cached_count" to 1200,
            "cached_album_size" to 99,
            "saf_backup_tree" to "content://com.android.externalstorage.documents/tree/primary",
            "export_uri" to "content://media/external/file/123",
            "last_scan_timestamp" to 999_999L
        )

        val json = GalleryBackup.exportToJson(source)
        val prefsObj = JSONObject(json).getJSONObject("prefs")
        assertEquals(1, prefsObj.length())
        assertTrue(prefsObj.has("grid_cols"))
        assertFalse(prefsObj.has("lastUpdateCheck"))
        assertFalse(prefsObj.has("notifiedCode"))
        assertFalse(prefsObj.has("cached_count"))
        assertFalse(prefsObj.has("cached_album_size"))
        assertFalse(prefsObj.has("saf_backup_tree"))
        assertFalse(prefsObj.has("export_uri"))
        assertFalse(prefsObj.has("last_scan_timestamp"))

        // Even if a hand-edited backup contains volatile keys, import skips them cleanly
        val handEdited = """
            {
              "appId": "com.sahl.gallery",
              "schemaVersion": 1,
              "prefs": {
                "grid_cols": { "type": "int", "value": 2 },
                "lastUpdateCheck": { "type": "long", "value": 123456789 },
                "saf_export_uri": { "type": "string", "value": "content://bad" }
              }
            }
        """.trimIndent()
        val prefs = FakeSharedPreferences()
        val result = GalleryBackup.restoreFromJson(prefs, handEdited)
        assertTrue(result is GalleryBackup.RestoreResult.Success)
        val success = result as GalleryBackup.RestoreResult.Success
        assertEquals(1, success.entries.size)
        assertEquals(2, success.skippedVolatileCount)
        assertEquals(2, prefs.getInt("grid_cols", 3))
        assertFalse(prefs.contains("lastUpdateCheck"))
        assertFalse(prefs.contains("saf_export_uri"))
    }

    @Test
    fun backupRejectsMalformedWrongAppUnsupportedSchemaAndEmptyWithoutMutatingPrefs() {
        val existing = FakeSharedPreferences(
            mapOf(
                "grid_cols" to 4,
                "show_hidden" to true
            )
        )

        val invalidPayloads = listOf(
            "",
            "   \n\t  ",
            "{not valid json",
            """{"appId":"com.sahl.camera","schemaVersion":1,"prefs":{"grid_cols":{"type":"int","value":2}}}""",
            """{"schemaVersion":1,"prefs":{"grid_cols":{"type":"int","value":2}}}""",
            """{"appId":"com.sahl.gallery","schemaVersion":2,"prefs":{"grid_cols":{"type":"int","value":2}}}""",
            """{"appId":"com.sahl.gallery","schemaVersion":0,"prefs":{"grid_cols":{"type":"int","value":2}}}""",
            """{"appId":"com.sahl.gallery","schemaVersion":"1","prefs":{"grid_cols":{"type":"int","value":2}}}""",
            """{"appId":"com.sahl.gallery","schemaVersion":1,"prefs":{}}""",
            """{"appId":"com.sahl.gallery","schemaVersion":1}""",
            """{"appId":"com.sahl.gallery","schemaVersion":1,"prefs":{"lastUpdateCheck":{"type":"long","value":123}}}""",
            """{"appId":"com.sahl.gallery","schemaVersion":1,"prefs":{"grid_cols":{"type":"int","value":"four"}}}"""
        )

        for (payload in invalidPayloads) {
            val res = GalleryBackup.restoreFromJson(existing, payload)
            assertTrue("Expected error for payload: $payload", res is GalleryBackup.RestoreResult.Error)
        }

        // Existing preferences must remain completely untouched
        assertEquals(0, existing.applyCount)
        assertFalse(existing.clearCalled)
        assertEquals(4, existing.getInt("grid_cols", 3))
        assertEquals(true, existing.getBoolean("show_hidden", false))
    }

    @Test
    fun vaultMediaMimeAndFolderRoutingSeparatesImagesAndVideos() {
        val mp4 = File("VAULT_1700000000.mp4")
        val mkv = File("VAULT_1700000001.mkv")
        val mov = File("VAULT_1700000002.MOV")
        val webm = File("VAULT_1700000003.webm")

        assertEquals("video/mp4", MediaRepo.detectVaultMimeType(mp4))
        assertEquals("video/x-matroska", MediaRepo.detectVaultMimeType(mkv))
        assertEquals("video/quicktime", MediaRepo.detectVaultMimeType(mov))
        assertEquals("video/webm", MediaRepo.detectVaultMimeType(webm))
        assertTrue(MediaRepo.isVaultVideoFile(mp4))
        assertTrue(MediaRepo.isVaultVideoFile(mkv))
        assertEquals("Movies/SahlGallery", GalleryToolsHub.vaultRestoreRelativePath(mp4))
        assertEquals("Movies/SahlGallery", GalleryToolsHub.vaultRestoreRelativePath(mov))

        val jpg = File("VAULT_1700000010.jpg")
        val png = File("VAULT_1700000011.PNG")
        val heic = File("VAULT_1700000012.heic")
        val unknown = File("VAULT_1700000013.unknownext")

        assertEquals("image/jpeg", MediaRepo.detectVaultMimeType(jpg))
        assertEquals("image/png", MediaRepo.detectVaultMimeType(png))
        assertEquals("image/heic", MediaRepo.detectVaultMimeType(heic))
        assertEquals("image/jpeg", MediaRepo.detectVaultMimeType(unknown))
        assertFalse(MediaRepo.isVaultVideoFile(jpg))
        assertFalse(MediaRepo.isVaultVideoFile(heic))
        assertEquals("Pictures/SahlGallery", GalleryToolsHub.vaultRestoreRelativePath(jpg))
        assertEquals("Pictures/SahlGallery", GalleryToolsHub.vaultRestoreRelativePath(png))
    }

    @Test
    fun albumNamePathSanitizationPreventsTraversalAndPreservesSafeNames() {
        assertEquals("Family Trips", MediaRepo.sanitizeAlbumName("Family Trips"))
        assertEquals("رحلات العائلة", MediaRepo.sanitizeAlbumName("رحلات العائلة"))
        assertEquals("etcpasswd", MediaRepo.sanitizeAlbumName("../../etc/passwd"))
        assertEquals("abc", MediaRepo.sanitizeAlbumName("a/b\\c"))
        assertEquals("Trip2026", MediaRepo.sanitizeAlbumName("Trip\u0000\n\r2026"))
        assertEquals("Hidden", MediaRepo.sanitizeAlbumName("  ...Hidden...  "))
        assertEquals("SahlGallery", MediaRepo.sanitizeAlbumName(""))
        assertEquals("SahlGallery", MediaRepo.sanitizeAlbumName("   "))
        assertEquals("SahlGallery", MediaRepo.sanitizeAlbumName("../.."))
        assertEquals("SahlGallery", MediaRepo.sanitizeAlbumName("/\\..."))
    }

    @Test
    fun android14PlusMediaPermissionStateEvaluatesFullPartialAndDenied() {
        // API 34+: full images + video -> FULL
        assertEquals(
            MediaAccessState.FULL,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 34,
                hasImages = true,
                hasVideo = true,
                hasVisualUserSelected = true,
                hasReadExternal = false
            )
        )
        // API 34+: READ_MEDIA_VISUAL_USER_SELECTED without full images+video -> PARTIAL
        assertEquals(
            MediaAccessState.PARTIAL,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 34,
                hasImages = false,
                hasVideo = false,
                hasVisualUserSelected = true,
                hasReadExternal = false
            )
        )
        assertEquals(
            MediaAccessState.PARTIAL,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 35,
                hasImages = true,
                hasVideo = false,
                hasVisualUserSelected = true,
                hasReadExternal = false
            )
        )
        // API 34+: none granted -> DENIED
        assertEquals(
            MediaAccessState.DENIED,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 34,
                hasImages = false,
                hasVideo = false,
                hasVisualUserSelected = false,
                hasReadExternal = false
            )
        )
        // API 33: requires both images & video (no partial access)
        assertEquals(
            MediaAccessState.FULL,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 33,
                hasImages = true,
                hasVideo = true,
                hasVisualUserSelected = false,
                hasReadExternal = false
            )
        )
        assertEquals(
            MediaAccessState.DENIED,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 33,
                hasImages = true,
                hasVideo = false,
                hasVisualUserSelected = true,
                hasReadExternal = false
            )
        )
        // API 30-32: READ_EXTERNAL_STORAGE
        assertEquals(
            MediaAccessState.FULL,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 32,
                hasImages = false,
                hasVideo = false,
                hasVisualUserSelected = false,
                hasReadExternal = true
            )
        )
        assertEquals(
            MediaAccessState.DENIED,
            GalleryToolsHub.evaluateMediaAccessState(
                sdkInt = 30,
                hasImages = true,
                hasVideo = true,
                hasVisualUserSelected = true,
                hasReadExternal = false
            )
        )

        assertEquals(
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO),
            GalleryToolsHub.mediaPermissionsToRequest(34).toList()
        )
        assertEquals(
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE),
            GalleryToolsHub.mediaPermissionsToRequest(32).toList()
        )
    }
}
