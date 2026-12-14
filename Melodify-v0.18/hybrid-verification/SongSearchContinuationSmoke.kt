import com.aniket.melodify.app.data.music.songSearchContinuationPayload
import com.aniket.melodify.app.data.music.songSearchContinuationToken
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private fun parse(source: String) = Json.parseToJsonElement(source).jsonObject

fun main() {
    val legacy = parse("""
        {"continuationContents":{"musicShelfContinuation":{"contents":[],
            "continuations":[{"nextContinuationData":{"continuation":"songs-next"}}]}}}
    """)
    val legacyPayload = checkNotNull(songSearchContinuationPayload(legacy))
    check(songSearchContinuationToken(legacyPayload) == "songs-next")

    val modern = parse("""
        {"onResponseReceivedActions":[
            {"appendContinuationItemsAction":{"continuationItems":[{"musicResponsiveListItemRenderer":{}}]}},
            {"appendContinuationItemsAction":{"continuationItems":[{"continuationItemRenderer":{
                "continuationEndpoint":{"continuationCommand":{"token":"next-page"}}}}]}}
        ]}
    """)
    val modernPayload = checkNotNull(songSearchContinuationPayload(modern))
    check(songSearchContinuationToken(modernPayload) == "next-page")

    val terminal = parse("""
        {"continuationContents":{"musicShelfContinuation":{"contents":[{"musicResponsiveListItemRenderer":{}}]}}}
    """)
    check(songSearchContinuationToken(checkNotNull(songSearchContinuationPayload(terminal))) == null)

    val unrelated = parse("""
        {"continuationContents":{"sectionListContinuation":{
            "continuations":[{"nextContinuationData":{"continuation":"unrelated"}}]}}}
    """)
    check(songSearchContinuationPayload(unrelated) == null)
    check(songSearchContinuationToken(parse("""{"continuations":[{"nextContinuationData":{"continuation":""}}]}""")) == null)
    val empty = parse("""{"onResponseReceivedCommands":[{"appendContinuationItemsAction":{"continuationItems":[]}}]}""")
    check(songSearchContinuationToken(checkNotNull(songSearchContinuationPayload(empty))) == null)
    println("6 song-search continuation checks passed")
}
