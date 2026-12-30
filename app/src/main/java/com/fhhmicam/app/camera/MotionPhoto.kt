package com.fhhmicam.app.camera

import java.io.ByteArrayOutputStream

private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
private val VIDEO_OFFSET = Regex("MicroVideoOffset=\"(\\d+)\"")

/** A JPEG with the clip appended, plus the XMP that Google Photos and other galleries need to play it. */
fun motionPhoto(jpeg: ByteArray, mp4: ByteArray, stillUs: Long): ByteArray {
    val out = ByteArrayOutputStream(jpeg.size + mp4.size + 2048)
    out.write(jpeg, 0, 2)
    var at = 2
    // The new packet goes after the existing APPn segments so EXIF stays first.
    while (at + 4 <= jpeg.size && jpeg[at] == 0xFF.toByte() && (jpeg[at + 1].toInt() and 0xF0) == 0xE0) {
        val length = 2 + ((jpeg[at + 2].toInt() and 0xFF) shl 8 or (jpeg[at + 3].toInt() and 0xFF))
        val oldXmp = String(jpeg, at + 4, minOf(XMP_HEADER.length, jpeg.size - at - 4), Charsets.ISO_8859_1) == XMP_HEADER
        if (!oldXmp) out.write(jpeg, at, length)
        at += length
    }
    val packet = (XMP_HEADER + xmp(mp4.size, stillUs)).toByteArray()
    out.write(0xFF)
    out.write(0xE1)
    out.write((packet.size + 2) shr 8)
    out.write((packet.size + 2) and 0xFF)
    out.write(packet)
    out.write(jpeg, at, jpeg.size - at)
    out.write(mp4)
    return out.toByteArray()
}

/** The clip inside a motion photo written by [motionPhoto], or null for a plain JPEG. */
fun motionVideo(file: ByteArray): ByteArray? {
    val head = String(file, 0, minOf(file.size, 128 * 1024), Charsets.ISO_8859_1)
    val length = VIDEO_OFFSET.find(head)?.groupValues?.get(1)?.toIntOrNull() ?: return null
    return if (length in 1 until file.size) file.copyOfRange(file.size - length, file.size) else null
}

private fun xmp(videoLength: Int, stillUs: Long) =
    """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
        """<rdf:Description rdf:about="" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"""" +
        """ xmlns:Container="http://ns.google.com/photos/1.0/container/"""" +
        """ xmlns:Item="http://ns.google.com/photos/1.0/container/item/"""" +
        """ GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="$stillUs"""" +
        """ GCamera:MicroVideo="1" GCamera:MicroVideoVersion="1" GCamera:MicroVideoOffset="$videoLength"""" +
        """ GCamera:MicroVideoPresentationTimestampUs="$stillUs">""" +
        """<Container:Directory><rdf:Seq>""" +
        """<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>""" +
        """<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoLength" Item:Padding="0"/></rdf:li>""" +
        """</rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>"""
