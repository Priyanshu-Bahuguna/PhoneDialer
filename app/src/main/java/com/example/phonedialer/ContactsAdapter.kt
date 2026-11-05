package com.example.phonedialer

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.util.Log
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class ContactsAdapter(
    private var allContacts: List<Contact>,
    private val onContactFetchRequest: (Contact, Int) -> Unit,
    private val onContactClick: (Contact) -> Unit,
    private val onUpdateClick: (Contact) -> Unit,
    private val onDeleteClick: (Contact) -> Unit,
    private val showUpdate: Boolean = true
) : RecyclerView.Adapter<ContactsAdapter.ContactViewHolder>() {

    private val TAG = "PhoneDialer_Adapter"
    private var filteredContacts: List<Contact> = allContacts
    private var selectedPosition: Int = -1

    class ContactViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvName: TextView = view.findViewById(R.id.tvContactName)
        val tvNumber: TextView = view.findViewById(R.id.tvContactNumber)
        val tvCallDetails: TextView = view.findViewById(R.id.tvCallDetails)
        val btnUpdate: TextView = view.findViewById(R.id.btnUpdateContact)
        val btnDelete: TextView = view.findViewById(R.id.btnDeleteContact)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ContactViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_contact, parent, false)
        return ContactViewHolder(view)
    }

    override fun onBindViewHolder(holder: ContactViewHolder, position: Int) {
        val contact = filteredContacts[position]
        holder.tvName.text = contact.name
        
        if (contact.phoneNumber == null || contact.name == "Loading..." || contact.name == contact.phoneNumber) {
            if (contact.phoneNumber == null) {
                holder.tvNumber.text = "Loading..."
            } else {
                holder.tvNumber.text = contact.phoneNumber
            }
            onContactFetchRequest(contact, position)
        } else {
            holder.tvNumber.text = contact.phoneNumber
        }

        if (contact.callType != null) {
            holder.tvCallDetails.visibility = View.VISIBLE
            holder.tvCallDetails.text = "${contact.callType} | ${contact.callDate} | ${contact.callTime}"
        } else {
            holder.tvCallDetails.visibility = View.GONE
        }

        holder.itemView.setOnClickListener { onContactClick(contact) }
        
        if (showUpdate) {
            holder.btnUpdate.visibility = View.VISIBLE
            holder.btnUpdate.setOnClickListener { onUpdateClick(contact) }
        } else {
            holder.btnUpdate.visibility = View.GONE
        }

        holder.btnDelete.setOnClickListener { onDeleteClick(contact) }
        
        holder.itemView.isSelected = (position == selectedPosition)
        if (position == selectedPosition) {
            holder.itemView.setBackgroundColor(0xFFDDDDDD.toInt()) // Light gray for selection
        } else {
            holder.itemView.background = null // Or default background
        }
    }

    override fun getItemCount() = filteredContacts.size

    fun updateContacts(newContacts: List<Contact>) {
        Log.d(TAG, "updateContacts: newCount=${newContacts.size}")
        allContacts = newContacts
        filter("") // Reset filter when data is updated
    }

    fun filter(query: String) {
        Log.d(TAG, "filter: query='$query'")
        filteredContacts = SearchUtils.filterContacts(allContacts, query)
        selectedPosition = -1
        notifyDataSetChanged()
    }

    fun setSelectedPosition(position: Int) {
        val oldPosition = selectedPosition
        selectedPosition = position
        notifyItemChanged(oldPosition)
        notifyItemChanged(selectedPosition)
    }

    fun getContactAt(position: Int): Contact? {
        return if (position in filteredContacts.indices) filteredContacts[position] else null
    }
}
