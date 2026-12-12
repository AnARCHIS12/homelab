package com.homelab.app.data.remote

import java.io.IOException

/**
 * A plain HTTP request refused for an instance that does not allow it. It must be an
 * [IOException]: OkHttp crashes the app on any other exception thrown during an async call.
 */
class CleartextBlockedException(instanceLabel: String) :
    IOException("Cleartext HTTP traffic is blocked for instance $instanceLabel")
