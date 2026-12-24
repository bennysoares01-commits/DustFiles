package com.benny.dustfiles

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import java.io.File

data class FileItem(val file: File, val subtitleOverride: String? = null)

class FileAdapter(context: Context, items: List<FileItem>) :
    ArrayAdapter<FileItem>(context, 0, items) {

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: LayoutInflater.from(context)
            .inflate(R.layout.item_file, parent, false)
        val item = getItem(position)!!
        val file = item.file

        view.findViewById<TextView>(R.id.tvIcon).text = Utils.iconFor(file)
        view.findViewById<TextView>(R.id.tvName).text = file.name

        val info = item.subtitleOverride ?: if (file.isDirectory) {
            val count = Utils.countItems(file)
            "$count ${if (count == 1) "item" else "itens"} • ${Utils.formatDate(file.lastModified())}"
        } else {
            "${Utils.formatSize(file.length())} • ${Utils.formatDate(file.lastModified())}"
        }
        view.findViewById<TextView>(R.id.tvInfo).text = info
        return view
    }
}
