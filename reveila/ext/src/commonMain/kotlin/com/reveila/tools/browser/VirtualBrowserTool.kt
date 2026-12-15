package com.reveila.tools.browser

import com.reveila.ai.ReveilaTool

/**
 * ReveilaTool integration for VirtualBrowser, allowing AutonomousAgent and AgenticFabric
 * to autonomously navigate web applications and coordinate user takeover.
 */
class VirtualBrowserTool(
    val browser: VirtualBrowser = VirtualBrowser()
) : ReveilaTool {

    override fun getName(): String = "virtual_browser"

    override fun getDescription(): String {
        return """
            PRIMARY tool for all web searches, news briefs, headlines, weather, and reading/interacting with web pages in the background. Always prefer this tool over terminal for any online lookup.
            IMPORTANT: When the user explicitly names a website or URL (e.g., "open weather.com and check Toronto"), ALWAYS call `navigate` to that website first rather than substituting a generic `search`.
            OPEN-SOURCE FIRST & FAST WAF PIVOT: Prefer open, bot-friendly sources (search result snippets, RSS/Atom feeds, public boards like USAJobs, Remotive, Greenhouse, Lever, company career pages, Wikipedia, arXiv, Open-Meteo) over strict bot-walled aggregators (Indeed, LinkedIn, Glassdoor, Zillow, etc.). If a site returns a bot/Cloudflare challenge (`CAPTCHA_DETECTED`) and the user did not explicitly require that exact site, pivot immediately to an open alternative instead of retrying or requesting takeover.
            Commands:
            - search: { "action": "search", "query": "latest technology news", "search_url": "optional custom search URL or template with {query}" } (searches the web and returns result links and snippets)
            - navigate: { "action": "navigate", "url": "https://example.com" }
            - type: { "action": "type", "target": "1", "text": "user@example.com" } (target is element index or #id)
            - click: { "action": "click", "target": "3" } (clicks links or buttons)
            - submit: { "action": "submit", "form": "1" } (submits form with current values)
            - snapshot: { "action": "snapshot" } (returns current page snapshot with interactive elements)
            - login / autofill: { "action": "login", "domain": "example.com", "submit": true } (auto-fills stored credentials and signs in without exposing password)
            - back: { "action": "back" } (navigates back)
            - request_takeover: { "action": "request_takeover", "reason": "CAPTCHA_DETECTED", "message": "Please solve captcha" }
        """.trimIndent()
    }

    override fun execute(args: Map<String, Any?>): String {
        val action = (args["action"] as? String)?.lowercase() ?: (args["command"] as? String)?.lowercase() ?: "snapshot"

        return try {
            when (action) {
                "search", "web_search", "find" -> {
                    val query = (args["query"] as? String)
                        ?: (args["q"] as? String)
                        ?: (args["text"] as? String)
                        ?: (args["target"] as? String)
                        ?: return "Error: 'query' parameter is required for search action."
                    val searchUrl = (args["search_url"] as? String)
                        ?: (args["searchUrl"] as? String)
                        ?: (args["source_url"] as? String)
                        ?: (args["sourceUrl"] as? String)
                        ?: (args["url"] as? String)
                    browser.search(query, searchUrl)
                    browser.getPageSnapshotForLlm()
                }

                "navigate", "open", "goto" -> {
                    val url = (args["url"] as? String) ?: (args["target"] as? String)
                        ?: return "Error: 'url' parameter is required for navigate action."
                    browser.navigate(url)
                    browser.getPageSnapshotForLlm()
                }

                "type", "fill", "input" -> {
                    val target = (args["target"] as? String) ?: (args["element"] as? String) ?: (args["id"] as? String)
                        ?: return "Error: 'target' (element index or selector) is required for type action."
                    val text = (args["text"] as? String) ?: (args["value"] as? String) ?: ""
                    browser.type(target, text)
                    "Successfully typed into element [$target].\n\n" + browser.getPageSnapshotForLlm()
                }

                "click", "press" -> {
                    val target = (args["target"] as? String) ?: (args["element"] as? String) ?: (args["id"] as? String)
                        ?: return "Error: 'target' (element index or selector) is required for click action."
                    browser.click(target)
                    "Successfully clicked [$target].\n\n" + browser.getPageSnapshotForLlm()
                }

                "submit" -> {
                    val formTarget = (args["form"] as? String) ?: (args["target"] as? String)
                    browser.submit(formTarget)
                    "Form submitted successfully.\n\n" + browser.getPageSnapshotForLlm()
                }

                "login", "autofill", "signin" -> {
                    val domain = (args["domain"] as? String) ?: (args["url"] as? String)
                    val autoSubmit = (args["submit"] as? Boolean) ?: (args["auto_submit"] as? Boolean) ?: true
                    val formTarget = (args["form"] as? String) ?: (args["target"] as? String)
                    browser.autofillLogin(domain, formTarget, autoSubmit)
                    val outcome = browser.lastLoginOutcomeMessage.ifBlank { "Credentials securely auto-filled and submitted." }
                    "$outcome\n\n" + browser.getPageSnapshotForLlm()
                }

                "back" -> {
                    browser.back()
                    browser.getPageSnapshotForLlm()
                }

                "reload", "refresh" -> {
                    browser.reload()
                    browser.getPageSnapshotForLlm()
                }

                "request_takeover", "handoff", "escalate" -> {
                    val reasonStr = (args["reason"] as? String)?.uppercase() ?: "MANUAL_TAKEOVER"
                    val reason = try {
                        TakeoverReason.valueOf(reasonStr)
                    } catch (_: Exception) {
                        TakeoverReason.MANUAL_TAKEOVER
                    }
                    val message = (args["message"] as? String) ?: "User takeover requested by autonomous browser agent."
                    val targetUrl = (args["url"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                        ?: (args["domain"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                    val state = browser.requestUserTakeover(reason, message, targetUrl)
                    "USER TAKEOVER INITIATED:\nStatus: ${state.status}\nReason: ${state.reason}\nMessage: ${state.message}\nCurrent URL: ${state.currentUrl}\nSession ID: ${state.activeSessionId}"
                }

                "snapshot", "status", "read" -> {
                    browser.getPageSnapshotForLlm()
                }

                else -> {
                    "Unknown browser action: '$action'. Available actions: navigate, type, click, submit, login, autofill, snapshot, back, reload, request_takeover."
                }
            }
        } catch (e: Exception) {
            "Browser Action Error [$action]: ${e.message}"
        }
    }
}
