package com.reveila.tools.browser

actual fun defaultPlatformLiveBrowserDriver(): LiveBrowserDriver? =
    HeadlessChromiumDriver.getOrCreateIfAvailable()
