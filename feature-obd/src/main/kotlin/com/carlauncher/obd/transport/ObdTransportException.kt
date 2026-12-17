package com.carlauncher.obd.transport

import com.carlauncher.contracts.obd.ObdError
import java.io.IOException

class ObdTransportException(
    val obdError: ObdError,
    message: String = obdError.toString(),
    cause: Throwable? = null
) : IOException(message, cause)
