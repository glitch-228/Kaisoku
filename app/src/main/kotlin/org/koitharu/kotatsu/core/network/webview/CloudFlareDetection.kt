package org.koitharu.kotatsu.core.network.webview

internal const val CF_STATE_ANUBIS = "anubis"

/**
 * JS that returns one of:
 *  - "ok"    — the real page is shown (no Cloudflare interstitial markers, body has content, which
 *              may be nothing but text: an ajax endpoint answering "0" is a loaded page)
 *  - "error" — hard-blocked ("Attention Required" / "Access Denied" title)
 *  - "wait"  — page is empty / still loading / still showing a CF challenge
 *  - "anubis" — active proof of work; do not restart its calculation
 */
internal const val CF_STATE_JS = """
	(function(){
		try {
			var href = (document.location && document.location.href) || '';
			// Chromium error documents and local/data pages are not a successful source response.
			if (!/^https?:\/\//i.test(href)) return 'wait';
			if (document.readyState !== 'interactive' && document.readyState !== 'complete') return 'wait';
			// Anubis runs its proof of work after the document has finished loading. Configuration
			// scripts remain until it redirects to the real page; cookie changes alone are not success.
			if (document.querySelectorAll('script#anubis_challenge[type="application/json"]').length &&
				document.querySelectorAll('script#anubis_version[type="application/json"]').length) return 'anubis';
			var t = (document.title || '').toLowerCase();
			if (t.indexOf('attention required') !== -1 || t.indexOf('access denied') !== -1) return 'error';
			if (t.indexOf('just a moment') !== -1 || t.indexOf('un instant') !== -1 ||
				t.indexOf('einen moment') !== -1 || t.indexOf('un momento') !== -1 ||
				t.indexOf('один момент') !== -1) return 'wait';
			var challengeNodes = document.querySelectorAll(
				'#challenge-running, #challenge-stage, #cf-challenge-running, ' +
				'.cf-browser-verification, #turnstile-wrapper, #cf-please-wait'
			);
			for (var i = 0; i < challengeNodes.length; i++) {
				var node = challengeNodes[i];
				var style = window.getComputedStyle(node);
				if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') continue;
				var rect = node.getBoundingClientRect();
				if (rect.width > 0 && rect.height > 0) return 'wait';
			}
			var body = document.body;
			if (!body) return 'wait';
			// An endpoint may legitimately answer with a bare text node - WordPress admin-ajax.php
			// replies with "0" - and children counts elements only, so an empty element list is not
			// proof the page is still loading. Only treat it as unfinished when there is no text
			// either.
			if (body.children.length === 0 && (body.textContent || '').trim().length === 0) return 'wait';
			return 'ok';
		} catch (e) { return 'wait'; }
	})()
"""
