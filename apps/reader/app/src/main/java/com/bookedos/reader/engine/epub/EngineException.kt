// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.reader.engine.epub

/**
 * The one failure a format reader reports. The message is written for the reader's own screen ("not an EPUB: no
 * container.xml"), so it names what is wrong with the file in plain words rather than where the code was.
 */
class EngineException(message: String) : Exception(message)
