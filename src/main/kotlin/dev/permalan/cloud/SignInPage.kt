// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import java.util.Base64

/**
 * The page the browser shows when a cloud sign-in comes back to the mod's local callback
 * (http://127.0.0.1:port/...). Self-contained HTML: the logo is inlined, nothing is fetched
 * from the network. Spanish or English, following the game's language.
 */
object SignInPage {
    const val KOFI_URL = "https://ko-fi.com/lxgnzlz05"

    private val logoDataUri: String? by lazy {
        runCatching {
            SignInPage::class.java.getResourceAsStream("/assets/permalan/icon.png")?.use {
                "data:image/png;base64," + Base64.getEncoder().encodeToString(it.readBytes())
            }
        }.getOrNull()
    }

    fun success(service: String, spanish: Boolean): String = page(
        spanish = spanish,
        ok = true,
        heading = if (spanish) "¡$service conectado!" else "$service connected!",
        body = if (spanish) "Ya puedes volver a Minecraft: PermaLAN sigue desde ahí."
        else "You can go back to Minecraft: PermaLAN takes it from here.",
    )

    fun failure(code: String, spanish: Boolean): String = page(
        spanish = spanish,
        ok = false,
        heading = if (spanish) "No se pudo terminar el inicio de sesión" else "Sign-in did not finish",
        body = (if (spanish) "Vuelve a Minecraft e inténtalo otra vez. Código: " else "Go back to Minecraft and try again. Code: ") +
            escapeHtml(code),
    )

    /** Ko-fi cup (Simple Icons, CC0). */
    private const val KOFI_PATH = "M11.351 2.715c-2.7 0-4.986.025-6.83.26C2.078 3.285 0 5.154 0 8.61c0 3.506.182 6.13 1.585 8.493 1.584 2.701 4.233 4.182 7.662 4.182h.83c4.209 0 6.494-2.234 7.637-4a9.5 9.5 0 0 0 1.091-2.338C21.792 14.688 24 12.22 24 9.208v-.415c0-3.247-2.13-5.507-5.792-5.87-1.558-.156-2.65-.208-6.857-.208m0 1.947c4.208 0 5.09.052 6.571.182 2.624.311 4.13 1.584 4.13 4v.39c0 2.156-1.792 3.844-3.87 3.844h-.935l-.156.649c-.208 1.013-.597 1.818-1.039 2.546-.909 1.428-2.545 3.064-5.922 3.064h-.805c-2.571 0-4.831-.883-6.078-3.195-1.09-2-1.298-4.155-1.298-7.506 0-2.181.857-3.402 3.012-3.714 1.533-.233 3.559-.26 6.39-.26m6.547 2.287c-.416 0-.65.234-.65.546v2.935c0 .311.234.545.65.545 1.324 0 2.051-.754 2.051-2s-.727-2.026-2.052-2.026m-10.39.182c-1.818 0-3.013 1.48-3.013 3.142 0 1.533.858 2.857 1.949 3.897.727.701 1.87 1.429 2.649 1.896a1.47 1.47 0 0 0 1.507 0c.78-.467 1.922-1.195 2.623-1.896 1.117-1.039 1.974-2.364 1.974-3.897 0-1.662-1.247-3.142-3.039-3.142-1.065 0-1.792.545-2.338 1.298-.493-.753-1.246-1.298-2.312-1.298"

    private fun page(spanish: Boolean, ok: Boolean, heading: String, body: String): String {
        val lang = if (spanish) "es" else "en"
        val accent = if (ok) "#55ff55" else "#ff5555"
        val mark = if (ok) "✔" else "✖"
        val logo = logoDataUri?.let { "<img class=\"logo\" src=\"$it\" alt=\"\">" } ?: ""
        // Browsers only let a script close a tab that a script opened; this one was opened by the game,
        // so window.close() is ignored (seen in Chrome). Say how to close it instead of promising it.
        val closing = if (spanish) "Ya puedes cerrar esta pestaña (<b>Ctrl+W</b>)." else "You can close this tab now (<b>Ctrl+W</b>)."
        val kofiTitle = if (spanish) "PermaLAN es gratis" else "PermaLAN is free"
        val kofiText = if (spanish) "Lo hago en mi tiempo libre. Si te ayuda, un café es un gran apoyo."
        else "I make it in my spare time. If it helps you, a coffee means a lot."
        val kofiButton = if (spanish) "Invítame a un café" else "Buy me a coffee"
        return """<!DOCTYPE html><html lang="$lang"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>PermaLAN</title>
<style>
@font-face{font-family:"Monocraft";font-display:swap;src:url("https://cdn.jsdelivr.net/gh/IdreesInc/Monocraft@e498bf70aeb25b4bdcff1e44d878fb2cb4f7c2a9/dist/Monocraft-otf/Monocraft.otf") format("opentype")}
:root{--mono:"Monocraft",ui-monospace,"Cascadia Mono",Consolas,"DejaVu Sans Mono",monospace}
*{box-sizing:border-box}
html,body{height:100%}
body{margin:0;display:grid;place-items:center;color:#fff;font:15px/1.55 system-ui,-apple-system,"Segoe UI",sans-serif;
background-color:#1b1410;
background-image:
 linear-gradient(rgba(0,0,0,.62),rgba(0,0,0,.62)),
 repeating-conic-gradient(#3b2a1d 0 25%,#46321f 0 50%);
background-size:auto,32px 32px}
.panel{position:relative;width:min(500px,92vw);padding:26px 26px 20px;background:rgba(16,0,16,.94);
border:2px solid transparent;border-image:linear-gradient(#5000ff,#28007f) 1;
box-shadow:0 0 0 2px rgba(16,0,16,.94),0 18px 50px rgba(0,0,0,.6)}
.head{display:flex;align-items:center;gap:14px}
.logo{width:56px;height:56px;flex:none}
.brand{font:13px var(--mono);letter-spacing:.08em;color:#aaa;text-transform:uppercase}
h1{margin:2px 0 0;font:700 19px/1.25 var(--mono);color:$accent;text-shadow:2px 2px 0 rgba(0,0,0,.55)}
p{margin:14px 0 0;color:#d8d8d8}
.row{display:flex;align-items:center;gap:12px;margin-top:18px;padding:10px 12px;background:#1a0a24;border:1px solid #2b1d3d;font:13px var(--mono);color:#aaa}
.kofi{display:flex;gap:14px;align-items:flex-start;margin-top:22px;padding-top:18px;border-top:2px solid #2b1d3d}
.kofi svg{width:34px;height:34px;flex:none;fill:#ff5e5b}
.kofi b{display:block;font:700 14px var(--mono);color:#ffcc66}
.kofi span{display:block;font-size:13.5px;color:#bdbdbd;line-height:1.45}
.kbtn{display:inline-flex;align-items:center;gap:8px;margin-top:10px;font:700 13px var(--mono);color:#fff;text-decoration:none;
padding:7px 12px;background:#ff5e5b;border:2px solid #000;box-shadow:inset 2px 2px 0 #ff9a97,inset -2px -2px 0 #c23c3a;
text-shadow:1px 1px 0 rgba(0,0,0,.35)}
.kbtn:hover{background:#ff7471}
.kbtn svg{width:16px;height:16px;fill:#fff}
</style></head><body><main class="panel">
<div class="head">$logo<div><div class="brand">PermaLAN</div><h1>$mark $heading</h1></div></div>
<p>$body</p>
<div class="row"><span>$closing</span></div>
<div class="kofi"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="$KOFI_PATH"/></svg>
<div><b>$kofiTitle</b><span>$kofiText</span>
<a class="kbtn" href="$KOFI_URL" target="_blank" rel="noopener"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="$KOFI_PATH"/></svg>$kofiButton</a></div></div>
</main></body></html>"""
    }

    fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}
