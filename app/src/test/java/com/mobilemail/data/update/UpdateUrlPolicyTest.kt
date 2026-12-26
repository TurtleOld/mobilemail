package com.mobilemail.data.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateUrlPolicyTest {

    @Test
    fun `allows https urls on official github hosts`() {
        val allowed = listOf(
            "https://api.github.com/repos/turtleold/mobilemail/releases",
            "https://github.com/turtleold/mobilemail/releases/download/v1.5.5/app-release.apk",
            "https://objects.githubusercontent.com/github-production-release-asset/12345",
            "https://release-assets.githubusercontent.com/github-production-release-asset/12345",
            "https://GITHUB.COM/turtleold/mobilemail/releases/download/v1.5.5/update-metadata.json",
            "https://github.com:443/turtleold/mobilemail/releases/download/v1.5.5/app-release.apk"
        )
        allowed.forEach { url ->
            assertTrue("Expected allowed URL: $url", UpdateUrlPolicy.isAllowedGithubUrl(url))
        }
    }

    @Test
    fun `rejects non-https schemes`() {
        val rejected = listOf(
            "http://api.github.com/repos/turtleold/mobilemail/releases",
            "http://github.com/turtleold/mobilemail/releases/download/v1.5.5/app-release.apk",
            "file:///data/local/tmp/app.apk",
            "content://com.example.provider/app.apk",
            "javascript:alert(1)"
        )
        rejected.forEach { url ->
            assertFalse("Expected rejected scheme: $url", UpdateUrlPolicy.isAllowedGithubUrl(url))
        }
    }

    @Test
    fun `rejects untrusted hosts spoofing ports userinfo and malformed urls`() {
        val rejected = listOf(
            "https://evil.example.com/app.apk",
            "https://evilgithub.com/turtleold/mobilemail/app.apk",
            "https://github.com.evil.com/turtleold/mobilemail/app.apk",
            "https://sub.github.com/turtleold/mobilemail/app.apk",
            "https://github.com:8443/turtleold/mobilemail/app.apk",
            "https://user:pass@github.com/turtleold/mobilemail/app.apk",
            "https://",
            "not-a-url",
            "",
            " https://github.com/turtleold/mobilemail/app.apk "
        )
        rejected.forEach { url ->
            assertFalse("Expected rejected URL: $url", UpdateUrlPolicy.isAllowedGithubUrl(url))
        }
    }
}
