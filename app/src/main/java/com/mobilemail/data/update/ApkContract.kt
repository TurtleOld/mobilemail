package com.mobilemail.data.update

import com.mobilemail.domain.model.UpdateReleaseManifest
import com.mobilemail.domain.port.ApkVerificationResult
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Данные об APK-файле, извлекаемые платформенно (PackageManager), но
 * сверяемые с манифестом чистой логикой ниже — без Android-зависимостей,
 * что делает контракт тестируемым в юните.
 */
data class ApkPackageFacts(
    val packageName: String,
    val versionCode: Int,
    val signatures: Set<String>?
)

/**
 * Сверяет скачанный APK с [UpdateReleaseManifest] и с уже установленным
 * приложением: размер, SHA-256, applicationId, versionCode, minSdk и
 * совместимость подписывающего сертификата. Не зависит от Android SDK,
 * поэтому проверяется напрямую в юнит-тестах.
 */
object ApkContract {

    fun verifySizeAndHash(file: File, manifest: UpdateReleaseManifest): ApkVerificationResult.Invalid? {
        if (file.length() != manifest.apkSizeBytes) {
            return ApkVerificationResult.Invalid("Размер скачанного файла не совпадает с ожидаемым")
        }
        val actualSha256 = sha256Of(file)
        if (!actualSha256.equals(manifest.apkSha256, ignoreCase = true)) {
            return ApkVerificationResult.Invalid("Контрольная сумма скачанного файла не совпадает")
        }
        return null
    }

    /**
     * Потоково копирует байты из [input] в [output], одновременно сверяя
     * размер и SHA-256 с [manifest]. При превышении ожидаемого размера или
     * несовпадении итоговых размера/контрольной суммы возвращает
     * [ApkVerificationResult.Invalid] — повторное чтение файла с диска не требуется.
     */
    fun copyAndVerifySizeAndHash(
        input: InputStream,
        output: OutputStream,
        manifest: UpdateReleaseManifest
    ): ApkVerificationResult.Invalid? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var totalBytes = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            totalBytes += read
            if (totalBytes > manifest.apkSizeBytes) {
                return ApkVerificationResult.Invalid("Размер скачанного файла не совпадает с ожидаемым")
            }
            digest.update(buffer, 0, read)
            output.write(buffer, 0, read)
        }
        if (totalBytes != manifest.apkSizeBytes) {
            return ApkVerificationResult.Invalid("Размер скачанного файла не совпадает с ожидаемым")
        }
        val actualSha256 = digest.digest().joinToString(separator = "") { "%02x".format(it) }
        if (!actualSha256.equals(manifest.apkSha256, ignoreCase = true)) {
            return ApkVerificationResult.Invalid("Контрольная сумма скачанного файла не совпадает")
        }
        return null
    }

    fun verifyPackageContract(
        facts: ApkPackageFacts,
        manifest: UpdateReleaseManifest,
        deviceSdkInt: Int
    ): ApkVerificationResult.Invalid? = when {
        facts.packageName != manifest.applicationId ->
            ApkVerificationResult.Invalid("Пакет APK не совпадает с MobileMail")
        facts.versionCode != manifest.versionCode ->
            ApkVerificationResult.Invalid("Версия APK не совпадает с ожидаемой")
        manifest.minSdk > deviceSdkInt ->
            ApkVerificationResult.Invalid("APK требует более новую версию Android")
        else -> null
    }

    /**
     * Fail-closed проверка совместимости подписи: если не удалось прочитать
     * подписи установленного приложения или самого APK, обновление отклоняется.
     */
    fun verifySignatureCompatibility(
        installedSignatures: Set<String>?,
        apkSignatures: Set<String>?
    ): ApkVerificationResult.Invalid? = when {
        installedSignatures.isNullOrEmpty() ->
            ApkVerificationResult.Invalid("Не удалось прочитать подпись установленного приложения")
        apkSignatures.isNullOrEmpty() ->
            ApkVerificationResult.Invalid("Не удалось прочитать подпись APK")
        installedSignatures != apkSignatures ->
            ApkVerificationResult.Invalid("Подпись APK несовместима с установленным приложением")
        else -> null
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString(separator = "") { "%02x".format(it) }
    }
}
