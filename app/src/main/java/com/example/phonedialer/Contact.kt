package com.example.phonedialer

data class Contact(
    val id: String,
    var name: String,
    var phoneNumber: String? = null,
    val photoUri: String? = null,
    var callType: String? = null,
    var callDate: String? = null,
    var callTime: String? = null
)
