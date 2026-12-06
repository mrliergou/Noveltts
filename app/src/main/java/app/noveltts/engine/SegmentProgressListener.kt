package app.noveltts.engine

/** 每批开始准备时触发；index 是原片段起点，total 是原片段总数，text 是本批正文。 */
fun interface SegmentProgressListener {
    fun onSegmentStart(index: Int, total: Int, text: String)
}
