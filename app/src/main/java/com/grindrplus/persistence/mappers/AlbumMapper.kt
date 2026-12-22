package com.grindrplus.persistence.mappers

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.persistence.model.AlbumContentEntity
import com.grindrplus.persistence.model.AlbumEntity
import de.robv.android.xposed.XposedHelpers.getObjectField

// Positions of the inputs of Grindr's full Album, AlbumBrief and AlbumBody (26.0.1) constructors, as used by the
// album hook and below.
const val ALBUM_INPUTS = 20
const val ALBUM_PROFILE_ID_INPUT = 1
const val ALBUM_IS_SHAREABLE_INPUT = 11
const val ALBUM_BRIEF_INPUTS = 8
const val ALBUM_BRIEF_VIEWABLE_INPUT = 4
const val ALBUM_BODY_INPUTS = 13
const val ALBUM_BODY_ALBUM_ID_INPUT = 0
const val ALBUM_BODY_OWNER_ID_INPUT = 1
const val ALBUM_BODY_HAS_PHOTO_INPUT = 4
const val ALBUM_BODY_HAS_VIDEO_INPUT = 5
const val ALBUM_BODY_VIEWABLE_INPUT = 6
const val ALBUM_BODY_VIEWABLE_UNTIL_INPUT = 11

// Looked up when used: the name table is installed after this file is loaded.
private val ALBUM_CLASS get() = GrindrNames.name(K.ALBUMS_ALBUM)
private val ALBUM_BRIEF_CLASS get() = GrindrNames.name(K.ALBUMS_ALBUM_BRIEF)
private val ALBUM_CONTENT_CLASS get() = GrindrNames.name(K.ALBUMS_ALBUM_CONTENT_ITEM)

/** Null when the album can't be read: it must not be saved under a made-up ID. */
fun Any.asAlbumToAlbumEntity(): AlbumEntity? {
    return try {
        val id = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_ALBUM_ID)) as Long
        val name = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_ALBUM_NAME)) as String?
        val profileId = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_PROFILE_ID)) as Long
        val createdAt = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_CREATED_AT)) as String
        val updatedAt = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_UPDATED_AT)) as String

        AlbumEntity(
            id = id,
            albumName = name,
            createdAt = createdAt,
            profileId = profileId,
            updatedAt = updatedAt
        )
    } catch (e: Throwable) {
        Logger.e("Error converting Album to AlbumEntity: ${e.message}")
        null
    }
}

/** Null when the item can't be read. [position] is its place in the album. */
fun Any.toAlbumContentEntity(albumId: Long, position: Int): AlbumContentEntity? {
    return try {
        val id = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT_ITEM_CONTENT_ID)) as Long
        val contentType = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT_ITEM_CONTENT_TYPE)) as String?
        val coverUrl = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT_ITEM_COVER_URL)) as String?
        val thumbUrl = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT_ITEM_THUMB_URL)) as String?
        val url = getObjectField(this, GrindrNames.name(K.ALBUMS_ALBUM_CONTENT_ITEM_URL)) as String?

        AlbumContentEntity(
            id = id,
            albumId = albumId,
            contentType = contentType,
            coverUrl = coverUrl,
            thumbUrl = thumbUrl,
            url = url,
            position = position
        )
    } catch (e: Throwable) {
        Logger.e("Error converting AlbumContent to AlbumContentEntity: ${e.message}")
        null
    }
}

fun AlbumEntity.toGrindrAlbumBrief(dbContent: AlbumContentEntity): Any {
    try {
        val albumBriefConstructor = GrindrPlus.loadClass(ALBUM_BRIEF_CLASS).constructors.first()
        return albumBriefConstructor.newInstance(
            id, // albumId
            profileId.toString(), // profileId
            dbContent.toGrindrAlbumContent(), // content
            false, // hasUnseenContent
            true, // albumViewable
            0, // albumNumber
            0, // totalAlbumsShared
            null // contentCount
        )
    } catch (e: Throwable) {
        Logger.e("Error creating AlbumBrief instance: ${e.message}")

        try {
            val albumBriefClass = GrindrPlus.loadClass(ALBUM_BRIEF_CLASS)
            val constructors = albumBriefClass.constructors
            Logger.d("Available constructors for AlbumBrief: ${constructors.size}")
            constructors.forEachIndexed { index, constructor ->
                Logger.d("Constructor $index: ${constructor.parameterTypes.joinToString()}")
            }
        } catch (e2: Throwable) {
            Logger.e("Failed to inspect AlbumBrief constructors: ${e2.message}")
        }

        throw e
    }
}

fun AlbumContentEntity.toGrindrAlbumContent(): Any {
    try {
        val albumContentConstructor = GrindrPlus.loadClass(ALBUM_CONTENT_CLASS).constructors.first()
        return albumContentConstructor.newInstance(
            id, // contentId
            contentType, // contentType
            url, // url
            false, // isProcessing
            thumbUrl, // thumbUrl
            coverUrl, // coverUrl
            -1 // remainingViews
        )
    } catch (e: Throwable) {
        Logger.e("Error creating AlbumContent instance: ${e.message}")

        try {
            val albumContentClass = GrindrPlus.loadClass(ALBUM_CONTENT_CLASS)
            val constructors = albumContentClass.constructors
            Logger.d("Available constructors for AlbumContent: ${constructors.size}")
            constructors.forEachIndexed { index, constructor ->
                Logger.d("Constructor $index: ${constructor.parameterTypes.joinToString()}")
            }
        } catch (e2: Throwable) {
            Logger.e("Failed to inspect AlbumContent constructors: ${e2.message}")
        }

        throw e
    }
}

fun AlbumEntity.toGrindrAlbumWithoutContent(viewableUntil: Long? = Long.MAX_VALUE): Any {
    try {
        val albumConstructor = GrindrPlus.loadClass(ALBUM_CLASS).constructors.first()
        return albumConstructor.newInstance(
            id, // albumId
            profileId, // profileId
            0, // sharedCount
            emptyList<Any>(), // content
            false, // isSelected
            false, // isPromoAlbum
            null, // promoAlbumName
            null, // promoAlbumProfileImage
            null, // promoAlbumData
            false, // hasUnseenContent
            true, // albumViewable
            true, // isShareable
            viewableUntil, // viewableUntil
            albumName, // albumName
            0, // albumNumber
            0, // totalAlbumsShared
            null, // contentCount
            createdAt, // createdAt
            updatedAt, // updatedAt
            emptyList<Any>() // sharedWithProfileIds
        )
    } catch (e: Throwable) {
        Logger.e("Error creating Album instance without content: ${e.message}")
        Logger.writeRaw(e.stackTraceToString())
        throw e
    }
}
