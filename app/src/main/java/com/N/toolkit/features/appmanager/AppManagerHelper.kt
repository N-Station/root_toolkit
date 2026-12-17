package com.N.toolkit.features.appmanager

import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.PrivilegeMode
import com.N.toolkit.core.ShellResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object AppManagerHelper {
    @Volatile
    var cachedApps: List<AppInfoItem> = emptyList()
        private set

    /**
     * 读取 App 列表（默认优先使用内存缓存，下拉刷新时传 forceRefresh = true）：
     * 优先使用当前最高权限 (ROOT -> SHIZUKU/ADB UID 2000)，无特权时回退 Android PackageManager API
     */
    suspend fun loadApps(context: Context, forceRefresh: Boolean = false): List<AppInfoItem> = withContext(Dispatchers.IO) {
        if (!forceRefresh && cachedApps.isNotEmpty()) return@withContext cachedApps
        val pm = context.packageManager
        val mode = PrivilegeManager.state.value.mode

        val result = if (mode.level >= PrivilegeMode.SHIZUKU.level) {
            val shellApps = loadAppsViaShell(pm)
            if (shellApps.isNotEmpty()) shellApps else loadAppsViaApi(pm)
        } else {
            loadAppsViaApi(pm)
        }
        cachedApps = result
        result
    }

    private suspend fun loadAppsViaShell(pm: PackageManager): List<AppInfoItem> {
        val allRes = PrivilegeManager.exec("pm list packages -f -u", log = false)
        if (!allRes.success || allRes.output.isBlank()) return emptyList()

        val disabledRes = PrivilegeManager.exec("pm list packages -d", log = false)
        val disabledSet = disabledRes.output.lines()
            .mapNotNull { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("package:")) trimmed.removePrefix("package:") else null
            }.toSet()

        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        val appMap = try {
            getInstalledApplicationsCompat(pm, flags).associateBy { it.packageName }
        } catch (_: Exception) {
            emptyMap()
        }

        val items = mutableListOf<AppInfoItem>()
        allRes.output.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (!line.startsWith("package:")) return@forEach
            val body = line.removePrefix("package:")
            val lastEq = body.lastIndexOf('=')
            if (lastEq <= 0) return@forEach
            val apkPath = body.substring(0, lastEq)
            val pkgName = body.substring(lastEq + 1).trim()
            if (pkgName.isEmpty()) return@forEach

            val appInfo = appMap[pkgName] ?: try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(pkgName, PackageManager.ApplicationInfoFlags.of(flags.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkgName, flags)
                }
            } catch (_: Exception) {
                null
            }

            var label = appInfo?.loadLabel(pm)?.toString()?.trim()
            if ((label.isNullOrEmpty() || label == pkgName) && apkPath.isNotEmpty()) {
                label = try {
                    val arch = pm.getPackageArchiveInfo(apkPath, 0)
                    arch?.applicationInfo?.apply {
                        sourceDir = apkPath
                        publicSourceDir = apkPath
                    }?.loadLabel(pm)?.toString()?.trim()
                } catch (_: Exception) {
                    null
                }
            }

            val isSystem = appInfo?.let { (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
                ?: (apkPath.startsWith("/system") || apkPath.startsWith("/product") || apkPath.startsWith("/system_ext") || apkPath.startsWith("/vendor"))
            val isSuspended = appInfo?.let { (it.flags and ApplicationInfo.FLAG_SUSPENDED) != 0 } ?: false
            val isEnabled = if (disabledSet.contains(pkgName)) false else (appInfo?.enabled ?: true)

            items.add(
                AppInfoItem(
                    packageName = pkgName,
                    appName = label?.takeIf { it.isNotEmpty() } ?: pkgName,
                    versionName = "",
                    versionCode = 1L,
                    targetSdk = appInfo?.targetSdkVersion ?: 0,
                    isSystem = isSystem,
                    isEnabled = isEnabled,
                    isSuspended = isSuspended,
                    sourceDir = appInfo?.sourceDir ?: apkPath,
                    splitDirs = appInfo?.splitSourceDirs?.toList() ?: emptyList()
                )
            )
        }
        return items.sortedBy { it.appName.lowercase() }
    }

    private fun loadAppsViaApi(pm: PackageManager): List<AppInfoItem> {
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        val packages = getInstalledPackagesCompat(pm, flags)
        return packages.mapNotNull { pkg ->
            val appInfo = pkg.applicationInfo ?: return@mapNotNull null
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isSuspended = (appInfo.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            AppInfoItem(
                packageName = pkg.packageName,
                appName = appInfo.loadLabel(pm).toString(),
                versionName = pkg.versionName ?: "1.0",
                versionCode = pkg.longVersionCode,
                targetSdk = appInfo.targetSdkVersion,
                isSystem = isSystem,
                isEnabled = appInfo.enabled,
                isSuspended = isSuspended,
                sourceDir = appInfo.sourceDir ?: "",
                splitDirs = appInfo.splitSourceDirs?.toList() ?: emptyList()
            )
        }.sortedBy { it.appName.lowercase() }
    }

    private fun getInstalledApplicationsCompat(pm: PackageManager, flags: Int) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(flags)
        }

    private fun getInstalledPackagesCompat(pm: PackageManager, flags: Int) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }

    /** 冻结/解冻（默认使用 pm disable-user --user 0 隐藏桌面图标） */
    suspend fun setAppEnabled(pkg: String, enable: Boolean): ShellResult {
        val cmd = if (enable) {
            "pm enable $pkg"
        } else {
            "pm disable-user --user 0 $pkg && am force-stop $pkg"
        }
        return PrivilegeManager.exec(cmd)
    }

    suspend fun setAppSuspended(pkg: String, suspend: Boolean): ShellResult {
        val cmd = if (suspend) {
            "pm suspend $pkg && am force-stop $pkg"
        } else {
            "pm unsuspend $pkg"
        }
        return PrivilegeManager.exec(cmd)
    }

    /** 完全卸载 (pm uninstall) */
    suspend fun uninstallAppDirect(pkg: String): ShellResult =
        PrivilegeManager.exec("pm uninstall $pkg")

    /** User 卸载 (pm uninstall --user 0) */
    suspend fun uninstallAppUser(pkg: String): ShellResult =
        PrivilegeManager.exec("pm uninstall --user 0 $pkg")

    /** 卸载应用：依次尝试 pm uninstall 与 pm uninstall --user 0 */
    suspend fun uninstallApp(pkg: String): ShellResult {
        val direct = uninstallAppDirect(pkg)
        if (direct.success) return direct
        return uninstallAppUser(pkg)
    }

    /**
     * 当 /system 为只读且常规卸载失败时，生成 Systemless 强制移除/覆盖模块 (.replace)
     */
    suspend fun generateForceRemoveModule(
        context: Context,
        app: AppInfoItem
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val rawDir = File(app.sourceDir).parent
                ?: throw IllegalStateException("无法解析 APK 所在目录: ${app.sourceDir}")
            val modSubDir = when {
                rawDir.startsWith("/system/") -> rawDir.removePrefix("/")
                rawDir.startsWith("/product/") ||
                    rawDir.startsWith("/system_ext/") ||
                    rawDir.startsWith("/vendor/") -> "system$rawDir"
                else -> throw IllegalStateException("非系统分区路径，请直接常规卸载: $rawDir")
            }

            val safePkg = app.packageName.replace(Regex("[^a-zA-Z0-9_]"), "_")
            val moduleId = "rm_${safePkg}"
            val zipFileName = "${moduleId}.zip"
            val tempZip = File(context.cacheDir, zipFileName)

            ZipOutputStream(tempZip.outputStream()).use { zos ->
                val prop = buildString {
                    appendLine("id=$moduleId")
                    appendLine("name=Remove ${app.appName}")
                    appendLine("version=${app.versionName}")
                    appendLine("versionCode=${app.versionCode}")
                    appendLine("author=RootToolkit")
                    appendLine("description=Systemless force remove/override ${app.packageName} ($rawDir)")
                }
                addBytesToZip(zos, "module.prop", prop.toByteArray())

                val customize = "#!/system/bin/sh\n" +
                    "ui_print \"- Force removing ${app.packageName} via .replace\"\n" +
                    "set_perm_recursive \$MODPATH/system 0 0 0755 0644\n"
                addBytesToZip(zos, "customize.sh", customize.toByteArray())

                // 放置 .replace 标记目录覆盖原 APK 目录
                addBytesToZip(zos, "$modSubDir/.replace", ByteArray(0))
            }

            saveToDownloads(context, "RootToolkit/modules", zipFileName, "application/zip") { out ->
                tempZip.inputStream().use { it.copyTo(out) }
            }
            PrivilegeManager.appendLog("生成强制移除覆盖模块: Download/RootToolkit/modules/$zipFileName")
            tempZip.absolutePath
        }
    }

    suspend fun extractApk(context: Context, app: AppInfoItem): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val baseFile = File(app.sourceDir)
            require(baseFile.exists()) { "无法读取源 APK: ${app.sourceDir}" }

            val safeName = "${app.appName}_${app.versionName}".replace(Regex("[^a-zA-Z0-9._-]"), "_")
            if (app.splitDirs.isEmpty()) {
                val fileName = "$safeName.apk"
                saveToDownloads(context, "RootToolkit/apks", fileName, "application/vnd.android.package-archive") { out ->
                    FileInputStream(baseFile).use { it.copyTo(out) }
                }
                "Download/RootToolkit/apks/$fileName"
            } else {
                val fileName = "$safeName.apks"
                saveToDownloads(context, "RootToolkit/apks", fileName, "application/zip") { out ->
                    ZipOutputStream(out).use { zos ->
                        addFileToZip(zos, baseFile, "base.apk")
                        app.splitDirs.forEach { splitPath ->
                            val f = File(splitPath)
                            if (f.exists()) addFileToZip(zos, f, f.name)
                        }
                    }
                }
                "Download/RootToolkit/apks/$fileName (Split APKs)"
            }
        }
    }

    suspend fun generateSystemModule(
        context: Context,
        app: AppInfoItem,
        asPrivApp: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val baseFile = File(app.sourceDir)
            require(baseFile.exists()) { "无法读取源 APK: ${app.sourceDir}" }

            val safePkg = app.packageName.replace(Regex("[^a-zA-Z0-9_]"), "_")
            val moduleId = "sys_${safePkg}"
            val appFolderName = app.appName.replace(Regex("[^a-zA-Z0-9_]"), "_").ifEmpty { safePkg }
            val targetSubDir = if (asPrivApp) "system/priv-app/$appFolderName" else "system/app/$appFolderName"
            val zipFileName = "${moduleId}_v${app.versionCode}.zip"

            val tempZip = File(context.cacheDir, zipFileName)
            ZipOutputStream(tempZip.outputStream()).use { zos ->
                val prop = buildString {
                    appendLine("id=$moduleId")
                    appendLine("name=${app.appName} (Systemized)")
                    appendLine("version=${app.versionName}")
                    appendLine("versionCode=${app.versionCode}")
                    appendLine("author=RootToolkit")
                    appendLine("description=Convert ${app.packageName} to ${if (asPrivApp) "priv-app" else "system app"} (Android 17 ready)")
                }
                addBytesToZip(zos, "module.prop", prop.toByteArray())

                val customize = "#!/system/bin/sh\nset_perm_recursive \$MODPATH/system 0 0 0755 0644\n"
                addBytesToZip(zos, "customize.sh", customize.toByteArray())

                addFileToZip(zos, baseFile, "$targetSubDir/$appFolderName.apk")

                extractArm64LibsToZip(baseFile, "$targetSubDir/lib/arm64", zos)
                app.splitDirs.forEach { splitPath ->
                    val splitFile = File(splitPath)
                    if (splitFile.exists() && splitFile.name.contains("arm64")) {
                        extractArm64LibsToZip(splitFile, "$targetSubDir/lib/arm64", zos)
                    }
                }

                if (asPrivApp) {
                    val privPerms = collectPrivilegedPermissions(context, app.packageName)
                    if (privPerms.isNotEmpty()) {
                        val xml = buildString {
                            appendLine("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                            appendLine("<permissions>")
                            appendLine("    <privapp-permissions package=\"${app.packageName}\">")
                            privPerms.forEach { perm ->
                                appendLine("        <permission name=\"$perm\"/>")
                            }
                            appendLine("    </privapp-permissions>")
                            appendLine("</permissions>")
                        }
                        addBytesToZip(
                            zos,
                            "system/etc/permissions/privapp-permissions-${app.packageName}.xml",
                            xml.toByteArray()
                        )
                    }
                }
            }

            saveToDownloads(context, "RootToolkit/modules", zipFileName, "application/zip") { out ->
                tempZip.inputStream().use { it.copyTo(out) }
            }
            PrivilegeManager.appendLog("生成系统模块: Download/RootToolkit/modules/$zipFileName")
            tempZip.absolutePath
        }
    }

    suspend fun flashModuleViaRoot(localZipPath: String): ShellResult {
        val cmd = "if command -v ksud >/dev/null 2>&1; then ksud module install \"$localZipPath\"; elif command -v apd >/dev/null 2>&1; then apd module install \"$localZipPath\"; elif command -v magisk >/dev/null 2>&1; then magisk --install-module \"$localZipPath\"; else echo '未找到 ksud/apd/magisk 命令行工具' && exit 1; fi"
        return PrivilegeManager.exec(cmd)
    }

    private fun collectPrivilegedPermissions(context: Context, packageName: String): List<String> {
        val pm = context.packageManager
        val pkgInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            }
        } catch (_: Exception) {
            return emptyList()
        }
        val requested = pkgInfo.requestedPermissions ?: return emptyList()
        return requested.filter { permName ->
            try {
                val pInfo = pm.getPermissionInfo(permName, 0)
                @Suppress("DEPRECATION")
                val protection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pInfo.protectionFlags
                } else {
                    pInfo.protectionLevel
                }
                (protection and PermissionInfo.PROTECTION_FLAG_PRIVILEGED) != 0
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun extractArm64LibsToZip(apkFile: File, targetDir: String, zos: ZipOutputStream) {
        try {
            ZipFile(apkFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.startsWith("lib/arm64-v8a/") && entry.name.endsWith(".so")) {
                        val libName = entry.name.substringAfterLast("/")
                        zos.putNextEntry(ZipEntry("$targetDir/$libName"))
                        zip.getInputStream(entry).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun addFileToZip(zos: ZipOutputStream, file: File, entryName: String) {
        zos.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { it.copyTo(zos) }
        zos.closeEntry()
    }

    private fun addBytesToZip(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(bytes)
        zos.closeEntry()
    }

    fun saveToDownloads(
        context: Context,
        subDir: String,
        fileName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subDir")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore 创建文件失败")
            context.contentResolver.openOutputStream(uri)?.use(writer)
                ?: throw IllegalStateException("无法写入输出流")
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), subDir)
            dir.mkdirs()
            File(dir, fileName).outputStream().use(writer)
        }
    }
}
