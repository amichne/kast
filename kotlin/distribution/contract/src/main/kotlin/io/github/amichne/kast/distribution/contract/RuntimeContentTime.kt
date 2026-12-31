package io.github.amichne.kast.distribution.contract

/**
 * The modification time of each runtime file and of each shared JDK file, in seconds since 1970: 2000-01-01 UTC. The
 * path of such a file names its content, so the time carries no information. An index records it for each file. With
 * the time of the installation, a restored index makes the IDE index those files again on every machine but its own.
 *
 * The installer and the installed Control both write it. Go takes the number from the generated contracts.
 */
const val RUNTIME_CONTENT_TIME_SECONDS = 946_684_800
