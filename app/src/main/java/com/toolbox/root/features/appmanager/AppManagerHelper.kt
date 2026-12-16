package com.toolbox.root.features.appmanager

import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.core.ShellResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object AppManagerHelper {

    suspend fun loadApps(context: Context): List<AppInfoItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }

        packages.mapNotNull { pkg ->
            val appInfo = pkg.applicationInfo ?: return@mapNotNull null
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isSuspended = (appInfo.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            val vCode = pkg.longVersionCode
            AppInfoItem(
                packageName = pkg.packageName,
                appName = appInfo.loadLabel(pm).toString(),
                versionName = pkg.versionName ?: "1.0",
                versionCode = vCode,
                targetSdk = appInfo.targetSdkVersion,
                isSystem = isSystem,
                isEnabled = appInfo.enabled,
                isSuspended = isSuspended,
                sourceDir = appInfo.sourceDir ?: "",
                splitDirs = appInfo.splitSourceDirs?.toList() ?: emptyList()
            )
        }.sortedBy { it.appName.lowercase() }
    }

    suspend fun setAppEnabled(pkg: String, enable: Boolean): ShellResult {
        val cmd = if (enable) "pm enable $pkg" else "pm disable-user --user 0 $pkg"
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

    suspend fun extractApk(context: Context, app: AppInfoItem): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val baseFile = File(app.sourceDir)
            require(baseFile.exists()) { "无法读取源 APK: ${app.sourceDir}" }

            val safeName = "${app.appName}_${app.versionName}".replace(Regex("[^a-zA-Z0-9._-]"), "_")
            if (app.splitDirs.isEmpty()) {
                val fileName = "$safeName.apk"
                saveToDownloads(context, "RootToolbox/apks", fileName, "application/vnd.android.package-archive") { out ->
                    FileInputStream(baseFile).use { it.copyTo(out) }
                }
                "Download/RootToolbox/apks/$fileName"
            } else {
                val fileName = "$safeName.apks"
                saveToDownloads(context, "RootToolbox/apks", fileName, "application/zip") { out ->
                    ZipOutputStream(out).use { zos ->
                        addFileToZip(zos, baseFile, "base.apk")
                        app.splitDirs.forEach { splitPath ->
                            val f = File(splitPath)
                            if (f.exists()) addFileToZip(zos, f, f.name)
                        }
                    }
                }
                "Download/RootToolbox/apks/$fileName (Split APKs)"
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
                    appendLine("author=RootToolbox")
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

            saveToDownloads(context, "RootToolbox/modules", zipFileName, "application/zip") { out ->
                tempZip.inputStream().use { it.copyTo(out) }
            }
            PrivilegeManager.appendLog("生成系统模块: Download/RootToolbox/modules/$zipFileName")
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
