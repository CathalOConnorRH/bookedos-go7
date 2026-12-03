// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.feeds.core.sync

/**
 * A recorded server for the sync clients' tests: answers by method and a piece of the address (the last route added
 * that matches wins), keeps every request for the asserts, and answers 404 to anything unplanned.
 */
class FakeHttp : Http {
    val requests = ArrayList<HttpRequest>()
    private val routes = ArrayList<Triple<String, String, (HttpRequest) -> HttpResponse>>()

    fun on(method: String, urlPart: String, answer: (HttpRequest) -> HttpResponse): FakeHttp {
        routes += Triple(method, urlPart, answer); return this
    }

    fun on(method: String, urlPart: String, body: String, status: Int = 200, headers: Map<String, List<String>> = emptyMap()): FakeHttp =
        on(method, urlPart) { HttpResponse(status, body, headers) }

    override fun send(request: HttpRequest): HttpResponse {
        requests += request
        val route = routes.lastOrNull { it.first == request.method && it.second in request.url }
        return route?.third?.invoke(request) ?: HttpResponse(404, "not planned: ${request.method} ${request.url}")
    }

    fun only(method: String, urlPart: String): List<HttpRequest> = requests.filter { it.method == method && urlPart in it.url }

    companion object {
        fun fixture(path: String): String = FakeHttp::class.java.getResource("/sync/$path")!!.readText()
    }
}
