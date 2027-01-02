package com.neuromaniac.phantomfetch.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class FetchSettings(
    val interceptEnabled: Boolean = true,
    val chromeInterceptEnabled: Boolean = true,
    val chromeAdoptEnabled: Boolean = true,
    val pauseInterceptUntilMs: Long = 0L,
    val networkPolicy: NetworkPolicy = NetworkPolicy.ANY,
    val onlyWhileCharging: Boolean = false,
    val autoResumeOnNetwork: Boolean = true,
    val maxParallelFiles: Int = 2,
    val maxThreadsPerFile: Int = 16,
    val glassLevel: GlassLevel = GlassLevel.FULL,
    val themeMode: ThemeMode = ThemeMode.OBSIDIAN,
    val accentStyle: AccentStyle = AccentStyle.ICE,
    val minSizeBytes: Long = 128L * 1024L,
    val preferredQuality: String = "1080p",
    val autoDownloadBest: Boolean = true,
    val clipboardPromptEnabled: Boolean = true,
    val ytDlpIgnoreSsl: Boolean = false,
    val extraBlacklist: Set<String> = emptySet(),
    val folderMode: DownloadFolderMode = DownloadFolderMode.DEFAULT,
    val customSubdir: String = "",
    val customTreeUri: String = "",
    val customTreeLabel: String = "",
) {
    fun isInterceptPaused(nowMs: Long = System.currentTimeMillis()): Boolean =
        pauseInterceptUntilMs > nowMs
}

class FetchPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("phantomfetch_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<FetchSettings> = _state.asStateFlow()

    fun current(): FetchSettings = _state.value

    fun update(transform: (FetchSettings) -> FetchSettings) {
        val next = transform(_state.value)
        prefs.edit()
            .putBoolean("intercept_enabled", next.interceptEnabled)
            .putBoolean("chrome_intercept_enabled", next.chromeInterceptEnabled)
            .putBoolean("chrome_adopt_enabled", next.chromeAdoptEnabled)
            .putLong("pause_intercept_until_ms", next.pauseInterceptUntilMs)
            .putString("network_policy", next.networkPolicy.name)
            .putBoolean("only_while_charging", next.onlyWhileCharging)
            .putBoolean("auto_resume_on_network", next.autoResumeOnNetwork)
            .putInt("max_parallel_files", next.maxParallelFiles.coerceIn(1, 4))
            .putInt("max_threads_per_file", next.maxThreadsPerFile.coerceIn(1, 32))
            .putString("glass_level", next.glassLevel.name)
            .putString("theme_mode", next.themeMode.name)
            .putString("accent_style", next.accentStyle.name)
            .putLong("min_size_bytes", next.minSizeBytes.coerceAtLeast(0L))
            .putString("preferred_quality", next.preferredQuality)
            .putBoolean("auto_download_best", next.autoDownloadBest)
            .putBoolean("clipboard_prompt_enabled", next.clipboardPromptEnabled)
            .putBoolean("ytdlp_ignore_ssl", next.ytDlpIgnoreSsl)
            .putStringSet("extra_blacklist", next.extraBlacklist)
            .putString("folder_mode", next.folderMode.name)
            .putString("custom_subdir", next.customSubdir)
            .putString("custom_tree_uri", next.customTreeUri)
            .putString("custom_tree_label", next.customTreeLabel)
            .apply()
        _state.value = next
    }

    fun pauseInterceptFor10Minutes() {
        update { it.copy(pauseInterceptUntilMs = System.currentTimeMillis() + 10L * 60L * 1000L) }
    }

    fun resumeInterceptNow() {
        update { it.copy(pauseInterceptUntilMs = 0L) }
    }

    fun getDomainThreadCap(host: String): Int? {
        val json = runCatching { JSONObject(prefs.getString("domain_caps", "{}") ?: "{}") }.getOrNull()
            ?: return null
        return if (json.has(host)) json.optInt(host, 4).coerceIn(1, 32) else null
    }

    fun setDomainThreadCap(host: String, cap: Int) {
        val json = runCatching { JSONObject(prefs.getString("domain_caps", "{}") ?: "{}") }
            .getOrDefault(JSONObject())
        json.put(host, cap.coerceIn(1, 32))
        prefs.edit().putString("domain_caps", json.toString()).apply()
    }

    private fun load(): FetchSettings = FetchSettings(
        interceptEnabled = prefs.getBoolean("intercept_enabled", true),
        chromeInterceptEnabled = prefs.getBoolean("chrome_intercept_enabled", true),
        chromeAdoptEnabled = prefs.getBoolean("chrome_adopt_enabled", true),
        pauseInterceptUntilMs = prefs.getLong("pause_intercept_until_ms", 0L),
        networkPolicy = runCatching {
            NetworkPolicy.valueOf(prefs.getString("network_policy", NetworkPolicy.ANY.name) ?: NetworkPolicy.ANY.name)
        }.getOrDefault(NetworkPolicy.ANY),
        onlyWhileCharging = prefs.getBoolean("only_while_charging", false),
        autoResumeOnNetwork = prefs.getBoolean("auto_resume_on_network", true),
        maxParallelFiles = prefs.getInt("max_parallel_files", 2).coerceIn(1, 4),
        maxThreadsPerFile = prefs.getInt("max_threads_per_file", 16).coerceIn(1, 32),
        glassLevel = runCatching {
            GlassLevel.valueOf(prefs.getString("glass_level", GlassLevel.FULL.name) ?: GlassLevel.FULL.name)
        }.getOrDefault(GlassLevel.FULL),
        themeMode = runCatching {
            ThemeMode.valueOf(prefs.getString("theme_mode", ThemeMode.OBSIDIAN.name) ?: ThemeMode.OBSIDIAN.name)
        }.getOrDefault(ThemeMode.OBSIDIAN),
        accentStyle = runCatching {
            AccentStyle.valueOf(prefs.getString("accent_style", AccentStyle.ICE.name) ?: AccentStyle.ICE.name)
        }.getOrDefault(AccentStyle.ICE),
        minSizeBytes = prefs.getLong("min_size_bytes", 128L * 1024L).coerceAtLeast(0L),
        preferredQuality = prefs.getString("preferred_quality", "1080p") ?: "1080p",
        autoDownloadBest = prefs.getBoolean("auto_download_best", true),
        clipboardPromptEnabled = prefs.getBoolean("clipboard_prompt_enabled", true),
        ytDlpIgnoreSsl = prefs.getBoolean("ytdlp_ignore_ssl", false),
        extraBlacklist = prefs.getStringSet("extra_blacklist", emptySet())?.toSet() ?: emptySet(),
        folderMode = runCatching {
            DownloadFolderMode.valueOf(
                prefs.getString("folder_mode", DownloadFolderMode.DEFAULT.name) ?: DownloadFolderMode.DEFAULT.name,
            )
        }.getOrDefault(DownloadFolderMode.DEFAULT),
        customSubdir = prefs.getString("custom_subdir", "") ?: "",
        customTreeUri = prefs.getString("custom_tree_uri", "") ?: "",
        customTreeLabel = prefs.getString("custom_tree_label", "") ?: "",
    )
}
