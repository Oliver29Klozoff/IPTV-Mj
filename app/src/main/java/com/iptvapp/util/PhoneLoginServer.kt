package com.iptvapp.util

/**
 * "Set up with your phone" (the login screen): the phone fills in — or pastes — the login the
 * provider sent, and it arrives here, so nobody types a login with a TV remote. The plumbing
 * (one-time path, LAN only, 15-minute session, send limit, nothing logged) is [LanFormServer]'s.
 *
 * The page works without JavaScript (plain form posts), and with it shows a password Show/Hide
 * toggle, checks the fields before sending, and follows the TV's sign-in through `/status`: the
 * owner reports back with [markFailed] (the phone shows why and can send again) or [markDone].
 * Pasting the provider's whole message sends it here to be read by [CredentialParser] — the same
 * reader the login screen's Paste button uses — and fills the form for the person to check; the
 * paste itself is not kept.
 */
class PhoneLoginServer(
    preferredPort: Int = 9482,
    ttlMs: Long = DEFAULT_TTL_MS,
    clock: () -> Long = System::currentTimeMillis,
    /** False for a car box or another phone: the page then doesn't talk about a TV. */
    private val isTv: Boolean = true,
    private val decodeShare: (String) -> CredentialParser.ShareLogin? = { null },
) : LanFormServer<PhoneLoginServer.Login>(preferredPort, ttlMs, clock) {

    data class Login(val serverUrl: String, val username: String, val password: String) {
        // Never print a login by accident (logs, crash reports).
        override fun toString() = "Login(…)"
    }

    override val title = "Set up MKTV"

    private val your get() = yourDevice(isTv)

    override val rejection = "Fill in all three: the server address (like provider.tv:8080), your username and your password."

    override val tracksOutcome = true

    // Room for a pasted message (PASTE_MAX_CHARS) once URL-encoded: up to 9 bytes a character.
    override val maxBodyBytes = 64 * 1024

    override fun parse(body: String): Login? = parseLogin(body)

    override fun rejectionFor(body: String): String = problemWith(body) ?: rejection

    override fun handleAction(action: String, fields: Map<String, String>, js: Boolean): Reply? {
        if (action != "parse") return null
        val found = CredentialParser.parse(fields["t"].orEmpty(), decodeShare)
        val message = pasteSummary(found, isTv)
        val fill = found.kind == CredentialParser.Kind.LOGIN || found.kind == CredentialParser.Kind.SHARE_CODE
        if (js) {
            val json = buildString {
                append("{\"found\":").append(fill)
                append(",\"message\":").append(jsonString(message))
                if (fill) {
                    append(",\"server\":").append(jsonString(found.server))
                    append(",\"username\":").append(jsonString(found.username))
                    append(",\"password\":").append(jsonString(found.password))
                    append(",\"missing\":[").append(found.missing.joinToString(",") { "\"" + fieldId(it) + "\"" }).append(']')
                }
                append('}')
            }
            return jsonReply("200 OK", json)
        }
        return htmlReply(
            "200 OK",
            form(
                error = null,
                note = message,
                server = if (fill) found.server.orEmpty() else "",
                username = if (fill) found.username.orEmpty() else "",
                password = if (fill) found.password.orEmpty() else "",
                missing = if (fill) found.missing else emptySet(),
            ),
        )
    }

    override fun content(sent: Boolean, error: String?): String = if (sent) """
        <div class="icon" aria-hidden="true">✓</div>
        <h2>Sent to ${your}</h2>
        <p>MKTV is signing in now. Look at ${your}: if something needs fixing it will say so there, and you can come back to this page to send again.</p>
    """ else form(error = error, note = null, server = "", username = "", password = "", missing = emptySet())

    private fun form(
        error: String?,
        note: String?,
        server: String,
        username: String,
        password: String,
        missing: Set<CredentialParser.Field>,
    ): String {
        fun invalid(f: CredentialParser.Field) = if (f in missing) " aria-invalid=\"true\"" else ""
        fun fieldNote(f: CredentialParser.Field) = fieldId(f).let { id ->
            if (f in missing) "<p class=\"ferr\" id=\"${id}e\">$NOT_FOUND</p>" else "<p class=\"ferr\" id=\"${id}e\" hidden></p>"
        }
        return """
        <h2>Set up MKTV on ${your}</h2>
        <p>MKTV plays the TV service you already have. Your provider sent you a <b>server address</b>, <b>username</b> and <b>password</b> (by email, WhatsApp or text). Enter them here and they go straight to ${your}.</p>
        <details${if (note != null) " open" else ""}>
          <summary>Paste it instead</summary>
          <form method="POST" action="/$token" id="pf">
            <input type="hidden" name="a" value="parse">
            <p>Copy your provider's whole message, paste it here, and MKTV will find the details for you to check. Nothing is saved.</p>
            <p>Already use MKTV on this phone? In MKTV open Settings, Share login and tap Copy login, then paste it here.</p>
            <label for="t">Provider's message or copied login</label>
            <textarea id="t" name="t" rows="5" maxlength="$PASTE_MAX_CHARS" autocapitalize="off" autocorrect="off" spellcheck="false"></textarea>
            <button type="submit" class="alt">Find my login details</button>
          </form>
        </details>
        <p id="msg" role="status" aria-live="polite"${if (note == null) " hidden" else ""}>${escape(note.orEmpty())}</p>
        <p id="err" class="err" role="alert"${if (error == null) " hidden" else ""}>${escape(error.orEmpty())}</p>
        <form method="POST" action="/$token" id="lf" novalidate>
          <label for="s">Server address</label>
          <input id="s" type="text" name="s" inputmode="url" autocapitalize="off" autocorrect="off" spellcheck="false" autocomplete="off"
            placeholder="provider.tv:8080" aria-describedby="sh se" value="${escape(server)}"${invalid(CredentialParser.Field.SERVER)}>
          <small id="sh">Example: provider.tv:8080 or http://provider.tv:8080</small>
          ${fieldNote(CredentialParser.Field.SERVER)}
          <label for="u">Username</label>
          <input id="u" type="text" name="u" autocapitalize="off" autocorrect="off" spellcheck="false" autocomplete="off"
            aria-describedby="ue" value="${escape(username)}"${invalid(CredentialParser.Field.USERNAME)}>
          ${fieldNote(CredentialParser.Field.USERNAME)}
          <label for="p">Password</label>
          <div class="pw">
            <input id="p" type="password" name="p" autocapitalize="off" autocorrect="off" spellcheck="false" autocomplete="off"
              aria-describedby="pe" value="${escape(password)}"${invalid(CredentialParser.Field.PASSWORD)}>
            <button type="button" id="show" aria-controls="p" aria-pressed="false" hidden>Show</button>
          </div>
          ${fieldNote(CredentialParser.Field.PASSWORD)}
          <button type="submit" id="send">${sendLabel(isTv)}</button>
        </form>
        <div class="status" id="st" role="status" aria-live="polite" hidden></div>
        <script>${SCRIPT.replace("__YOUR__", your).replace("__T__", token).replace("__MAX__", PASTE_MAX_CHARS.toString())}</script>
        """.trimIndent()
    }

    companion object {
        /** Longest paste the phone page sends (well within [maxBodyBytes] once encoded). */
        const val PASTE_MAX_CHARS = 6000

        private const val NOT_FOUND = "Not found in your message — type it in."

        /**
         * The login from a form post (`s=…&u=…&p=…`), or null without all three or with a server
         * address that can't be one. The server is cleaned (quotes, spaces and line breaks pasted
         * around it go) but otherwise left as typed: the login screen decides https / http.
         * Username and password are trimmed, as typed ones are; nothing inside them changes.
         */
        fun parseLogin(body: String): Login? {
            val fields = LanFormServer.formFields(body) ?: return null
            val server = ServerAddress.clean(fields["s"].orEmpty())
            val username = fields["u"].orEmpty().trim()
            val password = fields["p"].orEmpty().trim()
            if (server.isEmpty() || username.isEmpty() || password.isEmpty()) return null
            val ok = ServerAddress.normalize(server) as? ServerAddress.Result.Ok ?: return null
            // Typed with http(s)://: kept with it (trailing slash dropped); otherwise as typed.
            val kept = if (ok.schemeTyped) ok.primary else server.trimEnd('/')
            return Login(kept, username, password)
        }

        /** What's wrong with a send, field by field, or null when [parseLogin] would take it. */
        fun problemWith(body: String): String? {
            val fields = LanFormServer.formFields(body) ?: return "That didn't arrive in one piece. Try again and tap Send."
            val problems = buildList {
                val address = ServerAddress.normalize(fields["s"].orEmpty())
                if (address is ServerAddress.Result.Error) add(ServerAddress.message(address.reason))
                if (fields["u"].orEmpty().isBlank()) add("Enter your username.")
                if (fields["p"].orEmpty().isBlank()) add("Enter your password.")
            }
            return problems.takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

        internal fun fieldId(f: CredentialParser.Field) = when (f) {
            CredentialParser.Field.SERVER -> "s"
            CredentialParser.Field.USERNAME -> "u"
            CredentialParser.Field.PASSWORD -> "p"
        }

        /** What Smart Paste found, for the phone page. */
        fun pasteSummary(found: CredentialParser.Result, isTv: Boolean = true): String =
            CredentialParser.describe(found, "tap ${sendLabel(isTv)}") +
                if (found.kind == CredentialParser.Kind.M3U) " On ${yourDevice(isTv)} choose Other setup options, then Add a playlist link." else ""

        internal fun sendLabel(isTv: Boolean) = if (isTv) "Send to TV" else "Send login"

        internal fun yourDevice(isTv: Boolean) = if (isTv) "your TV" else "your other device"

        // ES5 on purpose (old iPhone and Android browsers). Works on top of the plain form posts.
        private val SCRIPT = """
            (function(){
              var T='/__T__';
              function el(i){return document.getElementById(i);}
              if(!window.fetch){return;}
              function enc(o){var a=[];for(var k in o){a.push(encodeURIComponent(k)+'='+encodeURIComponent(o[k]));}return a.join('&');}
              function post(o){return fetch(T+'?js=1',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:enc(o),cache:'no-store'}).then(function(r){return r.json().catch(function(){return {error:'That couldn\'t be read. Try again.'};});});}
              function show(id,text){var n=el(id);n.textContent=text||'';n.hidden=!text;}
              function mark(f,text){var i=el(f);if(text){i.setAttribute('aria-invalid','true');}else{i.removeAttribute('aria-invalid');}show(f+'e',text);}
              var sh=el('show');sh.hidden=false;
              sh.onclick=function(){var p=el('p');var on=p.type==='password';p.type=on?'text':'password';sh.textContent=on?'Hide':'Show';sh.setAttribute('aria-pressed',on?'true':'false');};
              function lost(){show('err','Lost touch with __YOUR__. Make sure your phone is on the same Wi-Fi and the code is still on its screen.');}
              el('pf').onsubmit=function(e){e.preventDefault();show('err','');
                if(el('t').value.length>__MAX__){show('err','That\'s too long. Paste just the part with the server, username and password.');return;}
                post({a:'parse',t:el('t').value,js:'1'}).then(function(j){
                  if(j.error){show('err',j.error);return;}
                  if(j.found){el('s').value=j.server||'';el('u').value=j.username||'';el('p').value=j.password||'';}
                  mark('s','');mark('u','');mark('p','');
                  if(j.missing){for(var i=0;i<j.missing.length;i++){mark(j.missing[i],'$NOT_FOUND');}}
                  show('msg',j.message);
                }).catch(lost);};
              var busy=false;
              function trim(v){return v.replace(/^\s+|\s+${'$'}/g,'');}
              el('lf').onsubmit=function(e){e.preventDefault(); if(busy){return;}
                show('err','');show('msg','');
                var s=trim(el('s').value),u=trim(el('u').value),p=trim(el('p').value);
                mark('s',s?'':'Enter the server address.');mark('u',u?'':'Enter your username.');mark('p',p?'':'Enter your password.');
                if(!s){el('s').focus();return;} if(!u){el('u').focus();return;} if(!p){el('p').focus();return;}
                busy=true;el('send').disabled=true;
                post({s:s,u:u,p:p,js:'1'}).then(function(j){
                  if(j.ok){status('Sent. MKTV is signing in on __YOUR__…');poll();}
                  else{busy=false;el('send').disabled=false;show('err',j.error);}
                }).catch(function(){busy=false;el('send').disabled=false;lost();});};
              function status(t){var n=el('st');n.textContent=t;n.hidden=false;}
              function poll(){setTimeout(function(){
                fetch(T+'/status',{cache:'no-store'}).then(function(r){return r.json();}).then(function(j){
                  if(j.state==='working'){poll();return;}
                  busy=false;el('send').disabled=false;
                  if(j.state==='done'){el('lf').hidden=true;status('✓ Signed in. MKTV is loading your channels there. You can close this page.');return;}
                  el('st').hidden=true;
                  show('err',j.message||'MKTV couldn\'t sign in. Check the details and send again.');
                }).catch(function(){status('The code was closed. If MKTV shows your channels there, you\'re all set.');});
              },1200);}
            })();
        """.trimIndent()
    }
}
