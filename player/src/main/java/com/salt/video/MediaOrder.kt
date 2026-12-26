package com.salt.video

internal enum class HomeSort(val label: String) {
    Modified("最近修改"), Oldest("最早修改"), Title("名称升序"), Reverse("名称降序"),
    Duration("时长从长到短"), Shortest("时长从短到长"), Largest("大小从大到小"),
    Smallest("大小从小到大"), Format("文件格式"), Folder("所在文件夹"),
    Most("视频最多"), Least("视频最少")
}

internal val videoOrders = HomeSort.entries.filterNot { it == HomeSort.Most || it == HomeSort.Least }
internal val folderOrders = listOf(HomeSort.Title, HomeSort.Reverse, HomeSort.Modified, HomeSort.Oldest,
    HomeSort.Most, HomeSort.Least, HomeSort.Largest, HomeSort.Smallest)

internal fun List<Clip>.sortedForHome(sort: HomeSort): List<Clip> {
    val natural = NaturalVideoOrder()
    fun compareValue(x: Long, y: Long, ascending: Boolean): Int = when {
        x == y || (x <= 0 && y <= 0) -> 0
        x <= 0 -> 1
        y <= 0 -> -1
        ascending -> x.compareTo(y)
        else -> y.compareTo(x)
    }
    return sortedWith { a, b ->
        val order = when (sort) {
            HomeSort.Title -> natural.compare(a,b)
            HomeSort.Reverse -> natural.compare(b,a)
            HomeSort.Modified, HomeSort.Oldest -> compareValue(a.modified,b.modified,sort == HomeSort.Oldest)
            HomeSort.Duration, HomeSort.Shortest -> compareValue(a.duration,b.duration,sort == HomeSort.Shortest)
            HomeSort.Largest, HomeSort.Smallest -> compareValue(a.bytes,b.bytes,sort == HomeSort.Smallest)
            HomeSort.Format -> a.title.substringAfterLast('.', "").compareTo(b.title.substringAfterLast('.', ""), true)
            HomeSort.Folder -> natural.compareNames(a.folder,b.folder)
            HomeSort.Most, HomeSort.Least -> compareValue(a.duration,b.duration,sort == HomeSort.Least)
        }
        if (order != 0) order else natural.compare(a,b)
    }
}

internal fun List<Clip>.foldersBy(sort: HomeSort): List<Pair<String,Int>> {
    val grouped = groupBy { it.folder }
    return grouped.map { (name, clips) ->
        Clip(name, name.substringAfterLast('/'), name, clips.size.toLong(),
            clips.maxOf { it.modified }, clips.sumOf { it.bytes })
    }.sortedForHome(sort).map { it.uri to it.duration.toInt() }
}
