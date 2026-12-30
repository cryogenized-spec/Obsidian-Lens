package com.obsidianlens.feature.editor

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

internal fun toolOutputName(prefix:String,extension:String) =
    "${prefix}_${UUID.randomUUID().toString().take(8)}.$extension"

internal fun writeToolPng(bitmap: Bitmap, stream: OutputStream) {
    if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,stream)) throw IOException("PNG encoding failed")
}

internal fun saveToolImage(context:Context,bitmap:Bitmap,filename:String,folder:String):Uri {
    check(Build.VERSION.SDK_INT>=29)
    val resolver=context.contentResolver
    val values=ContentValues().apply{
        put(MediaStore.Images.Media.DISPLAY_NAME,filename)
        put(MediaStore.Images.Media.MIME_TYPE,"image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/$folder")
        put(MediaStore.Images.Media.IS_PENDING,1)
    }
    val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)?:throw IOException("Cannot create image")
    try{
        resolver.openOutputStream(uri)?.use{writeToolPng(bitmap,it)}?:throw IOException("Cannot write image")
        check(resolver.update(uri,ContentValues().apply{put(MediaStore.Images.Media.IS_PENDING,0)},null,null)>0)
        return uri
    }catch(e:Exception){runCatching{resolver.delete(uri,null,null)};throw e}
}

internal fun stageToolShare(context:Context,filename:String,write:(OutputStream)->Unit):Uri {
    val dir=File(context.cacheDir,"sanitized_shares").apply{mkdirs()}
    val file=File(dir,filename)
    try{
        file.outputStream().use(write)
        return FileProvider.getUriForFile(context,"${context.packageName}.obsidian.shareprovider",file)
    }catch(e:Exception){file.delete();throw e}
}

internal fun shareToolOutput(context:Context,uri:Uri,mime:String,title:String){
    val intent=Intent(Intent.ACTION_SEND).apply{
        type=mime
        putExtra(Intent.EXTRA_STREAM,uri)
        clipData=ClipData.newRawUri(title,uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent,title))
}
