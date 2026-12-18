package org.koitharu.kotatsu.scrobbling.mal.data

import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerStorage
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerType
import javax.inject.Inject
import javax.inject.Provider

class MALAuthenticator @Inject constructor(
	@ScrobblerType(ScrobblerService.MAL) private val storage: ScrobblerStorage,
	private val repositoryProvider: Provider<MALRepository>,
) : Authenticator {

	override fun authenticate(route: Route?, response: Response): Request? {
		val request = response.request
		if (request.url.host != "api.myanimelist.net" || response.priorResponse != null) return null
		val session = request.tag(org.koitharu.kotatsu.scrobbling.common.data.TrackerSession::class.java)
			?: return null
		synchronized(this) {
			if (storage.sessionVersion != session.revision || storage.accessToken != session.token ||
				request.header(CommonHeaders.AUTHORIZATION) != "Bearer ${session.token}" ||
				storage.refreshToken.isNullOrBlank()
			) return null
			// A refresh creates a new tracker session. Never replay a stale edit under it.
			runCatching { runBlocking { repositoryProvider.get().authorize(null) } }
				.onFailure { it.printStackTraceDebug() }
		}
		return null
	}
}
