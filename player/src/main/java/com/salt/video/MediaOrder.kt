@file:JvmName("HomeOrderOptions")
package com.salt.video

internal val videoOrders = HomeSort.entries.filterNot { it == HomeSort.Most || it == HomeSort.Least }
internal val folderOrders = listOf(HomeSort.Title, HomeSort.Reverse, HomeSort.Modified, HomeSort.Oldest,
    HomeSort.Most, HomeSort.Least, HomeSort.Largest, HomeSort.Smallest)
