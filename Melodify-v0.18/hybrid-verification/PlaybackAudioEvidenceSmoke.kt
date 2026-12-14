package com.aniket.melodify.app.playback

fun main(args: Array<String>) {
    check(observedAudioCodec("audio/flac", null) == ObservedAudioCodec.FLAC)
    check(observedAudioCodec("audio/mp4", "alac") == ObservedAudioCodec.ALAC)
    check(observedAudioCodec("audio/opus", "flac") == ObservedAudioCodec.OPUS)
    check(observedAudioCodec("audio/mp4", "mp4a.40.2") == ObservedAudioCodec.AAC)
    check(observedAudioCodec("audio/mp4", "mp4a.69") == ObservedAudioCodec.MP3)
    check(observedAudioCodec("audio/eac3-joc", null)?.lossless == false)
    check(observedAudioCodec("application/dash+xml", null) == null)
    check(observedAudioCodec("audio/raw", null) == ObservedAudioCodec.PCM)
    check(observedAudioCodec("unknown", "LOSSLESS") == null)
    check(confirmedLosslessDuration(180, 180))
    check(confirmedLosslessDuration(180, 183))
    check(!confirmedLosslessDuration(180, 184))
    check(!confirmedLosslessDuration(180, 210))
    check(!confirmedLosslessDuration(180, null))
    check(!confirmedLosslessDuration(null, 180))
    check(!confirmedLosslessDuration(450, 460))
    check(!confirmedLosslessDuration(0, 0))
    println("17 playback format and recording-length checks passed")
    if (args.size == 2) {
        check(observedAudioCodec("audio/${args[0]}", null)?.lossless == true)
        check(observedAudioCodec("audio/${args[1]}", null)?.lossless == false)
        println("Verified codec classification against generated FLAC and AAC file probes")
    }
}
