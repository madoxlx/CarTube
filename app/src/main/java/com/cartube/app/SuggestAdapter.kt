package com.cartube.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Filter
import android.widget.TextView

/** Dropdown adapter for the search box: shows exactly the list we give it (no built-in filtering). */
class SuggestAdapter(ctx: Context) : ArrayAdapter<String>(ctx, R.layout.suggestion) {
    private var data: List<String> = emptyList()
    private var history: Set<String> = emptySet()

    fun update(list: List<String>, historyItems: Set<String>) {
        data = list; history = historyItems
        clear(); addAll(list); notifyDataSetChanged()
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = super.getView(position, convertView, parent) as TextView
        val item = getItem(position)
        v.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (item in history) R.drawable.ic_history else R.drawable.ic_search, 0, 0, 0)
        return v
    }

    override fun getFilter(): Filter = object : Filter() {
        override fun performFiltering(constraint: CharSequence?) =
            FilterResults().apply { values = data; count = data.size }
        override fun publishResults(constraint: CharSequence?, results: FilterResults?) = notifyDataSetChanged()
    }
}
