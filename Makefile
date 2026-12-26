.PHONY: check lint detekt test assemble-debug assemble-release release-tag

ANDROID_HOME ?= $(HOME)/Android/Sdk
OAUTH_CLIENT_ID ?= test
GRADLE_FLAGS ?= --no-daemon --build-cache

check:
	ANDROID_HOME=$(ANDROID_HOME) OAUTH_CLIENT_ID=$(OAUTH_CLIENT_ID) ./gradlew $(GRADLE_FLAGS) :app:lintDebug :app:detekt :app:testDebugUnitTest :app:assembleDebug

lint:
	ANDROID_HOME=$(ANDROID_HOME) OAUTH_CLIENT_ID=$(OAUTH_CLIENT_ID) ./gradlew $(GRADLE_FLAGS) :app:lintDebug

detekt:
	ANDROID_HOME=$(ANDROID_HOME) OAUTH_CLIENT_ID=$(OAUTH_CLIENT_ID) ./gradlew $(GRADLE_FLAGS) :app:detekt

test:
	ANDROID_HOME=$(ANDROID_HOME) OAUTH_CLIENT_ID=$(OAUTH_CLIENT_ID) ./gradlew $(GRADLE_FLAGS) :app:testDebugUnitTest

assemble-debug:
	ANDROID_HOME=$(ANDROID_HOME) OAUTH_CLIENT_ID=$(OAUTH_CLIENT_ID) ./gradlew $(GRADLE_FLAGS) :app:assembleDebug

assemble-release:
	ANDROID_HOME=$(ANDROID_HOME) OAUTH_CLIENT_ID=$(OAUTH_CLIENT_ID) ./gradlew $(GRADLE_FLAGS) :app:assembleRelease

release-tag:
	@if [ -z "$(VERSION)" ]; then \
		echo "Usage: make release-tag VERSION=1.6.2"; \
		exit 1; \
	fi
	git tag "v$(VERSION)"
	git push origin "v$(VERSION)"
