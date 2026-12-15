package io.example.host

/** Stands in for an exception class that belongs to the host app, not to ComRaid or the platform. */
class HostException(message: String) : RuntimeException(message)
