package com.mobilemail.data.update

import com.mobilemail.domain.model.UpdateReleaseManifest
import com.mobilemail.domain.port.ApkVerificationResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

private const val APPLICATION_ID = "app.turtleold.mobilemail"

class ApkContractTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun manifest(
        versionCode: Int = 10505,
        minSdk: Int = 31,
        apkSizeBytes: Long = 8L,
        apkSha256: String = sha256Of("test-bytes".toByteArray())
    ) = UpdateReleaseManifest(
        versionName = "1.5.5",
        versionCode = versionCode,
        applicationId = APPLICATION_ID,
        minSdk = minSdk,
        apkDownloadUrl = "https://example.com/app.apk",
        apkSizeBytes = apkSizeBytes,
        apkSha256 = apkSha256
    )

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `accepts a file whose size and hash match the manifest`() {
        val bytes = "12345678".toByteArray()
        val file = tempFolder.newFile("app.apk").apply { writeBytes(bytes) }
        val manifest = manifest(apkSizeBytes = bytes.size.toLong(), apkSha256 = sha256Of(bytes))

        assertNull(ApkContract.verifySizeAndHash(file, manifest))
    }

    @Test
    fun `rejects a file whose size does not match the manifest`() {
        val file = tempFolder.newFile("app.apk").apply { writeBytes("short".toByteArray()) }
        val manifest = manifest(apkSizeBytes = 999L)

        val result = ApkContract.verifySizeAndHash(file, manifest)
        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `rejects a file whose hash does not match the manifest`() {
        val bytes = "12345678".toByteArray()
        val file = tempFolder.newFile("app.apk").apply { writeBytes(bytes) }
        val manifest = manifest(apkSizeBytes = bytes.size.toLong(), apkSha256 = "f".repeat(64))

        val result = ApkContract.verifySizeAndHash(file, manifest)
        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `accepts package facts that match the manifest`() {
        val facts = ApkPackageFacts(packageName = APPLICATION_ID, versionCode = 10505, signatures = null)
        assertNull(ApkContract.verifyPackageContract(facts, manifest(), deviceSdkInt = 34))
    }

    @Test
    fun `rejects a package name that does not match the manifest`() {
        val facts = ApkPackageFacts(packageName = "com.other.app", versionCode = 10505, signatures = null)
        val result = ApkContract.verifyPackageContract(facts, manifest(), deviceSdkInt = 34)
        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `rejects a versionCode that does not match the manifest`() {
        val facts = ApkPackageFacts(packageName = APPLICATION_ID, versionCode = 1, signatures = null)
        val result = ApkContract.verifyPackageContract(facts, manifest(versionCode = 10505), deviceSdkInt = 34)
        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `rejects an apk whose minSdk exceeds the device sdk`() {
        val facts = ApkPackageFacts(packageName = APPLICATION_ID, versionCode = 10505, signatures = null)
        val result = ApkContract.verifyPackageContract(facts, manifest(minSdk = 35), deviceSdkInt = 34)
        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `accepts matching signatures`() {
        val signatures = setOf("aabbcc")
        assertNull(ApkContract.verifySignatureCompatibility(signatures, signatures))
    }

    @Test
    fun `rejects an apk signed with a different certificate than the installed app`() {
        val result = ApkContract.verifySignatureCompatibility(setOf("aabbcc"), setOf("ddeeff"))
        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `rejects an apk whose signature could not be read`() {
        assertTrue(ApkContract.verifySignatureCompatibility(setOf("aabbcc"), null) is ApkVerificationResult.Invalid)
        assertTrue(ApkContract.verifySignatureCompatibility(setOf("aabbcc"), emptySet()) is ApkVerificationResult.Invalid)
    }

    @Test
    fun `rejects when the installed app signature is unknown or empty`() {
        assertTrue(ApkContract.verifySignatureCompatibility(null, setOf("aabbcc")) is ApkVerificationResult.Invalid)
        assertTrue(ApkContract.verifySignatureCompatibility(emptySet(), setOf("aabbcc")) is ApkVerificationResult.Invalid)
    }

    @Test
    fun `streaming copy accepts matching multi-chunk content and writes identical bytes`() {
        val bytes = ByteArray(DEFAULT_BUFFER_SIZE * 2 + 123) { (it % 251).toByte() }
        val manifest = manifest(apkSizeBytes = bytes.size.toLong(), apkSha256 = sha256Of(bytes))
        val output = ByteArrayOutputStream()

        val result = ApkContract.copyAndVerifySizeAndHash(ByteArrayInputStream(bytes), output, manifest)

        assertNull(result)
        assertArrayEquals(bytes, output.toByteArray())
    }

    @Test
    fun `streaming copy rejects content whose hash differs despite matching size`() {
        val original = "12345678".toByteArray()
        val tampered = "12345679".toByteArray()
        val manifest = manifest(apkSizeBytes = original.size.toLong(), apkSha256 = sha256Of(original))
        val output = ByteArrayOutputStream()

        val result = ApkContract.copyAndVerifySizeAndHash(ByteArrayInputStream(tampered), output, manifest)

        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `streaming copy rejects content shorter than expected`() {
        val expected = "12345678".toByteArray()
        val shorter = "1234".toByteArray()
        val manifest = manifest(apkSizeBytes = expected.size.toLong(), apkSha256 = sha256Of(expected))
        val output = ByteArrayOutputStream()

        val result = ApkContract.copyAndVerifySizeAndHash(ByteArrayInputStream(shorter), output, manifest)

        assertTrue(result is ApkVerificationResult.Invalid)
    }

    @Test
    fun `streaming copy rejects content larger than expected without writing overflow`() {
        val expected = "12345678".toByteArray()
        val larger = "1234567890".toByteArray()
        val manifest = manifest(apkSizeBytes = expected.size.toLong(), apkSha256 = sha256Of(expected))
        val output = ByteArrayOutputStream()

        val result = ApkContract.copyAndVerifySizeAndHash(ByteArrayInputStream(larger), output, manifest)

        assertTrue(result is ApkVerificationResult.Invalid)
        assertTrue(output.size() <= expected.size)
    }
}
