package com.example.phonedialer

import android.util.Log
import java.util.Locale

object SearchUtils {
    private const val TAG = "PhoneDialer_Search"

    fun filterContacts(allContacts: List<Contact>, query: String): List<Contact> {
        Log.d(TAG, "filterContacts: query='$query', totalContacts=${allContacts.size}")
        val lowerQuery = query.lowercase(Locale.getDefault()).trim()
        if (lowerQuery.isEmpty()) {
            return allContacts
        }

        val queryParts = lowerQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }
        
        val matchResults = allContacts.mapNotNull { contact ->
            val lowerName = contact.name.lowercase(Locale.getDefault())
            val lowerPhone = contact.phoneNumber?.lowercase(Locale.getDefault()) ?: ""
            val nameParts = lowerName.split(Regex("\\s+")).filter { it.isNotEmpty() }
            
            var bestScore = -2000
            var matched = false

            // 1. Tokenized match (e.g., "ar n" matches "Aryavrat Narayan")
            val matchIndices = findMatch(nameParts, queryParts)
            if (matchIndices != null) {
                val score = calculateScore(nameParts, queryParts, matchIndices)
                bestScore = maxOf(bestScore, score)
                matched = true
            }

            // 2. Fallback: Substring match on name
            if (lowerName.contains(lowerQuery)) {
                val score = if (lowerName.startsWith(lowerQuery)) -100 else -500
                bestScore = maxOf(bestScore, score)
                matched = true
            }

            // 3. Fallback: Phone number match
            if (lowerPhone.contains(lowerQuery)) {
                val score = if (lowerPhone.startsWith(lowerQuery)) -200 else -600
                bestScore = maxOf(bestScore, score)
                matched = true
            }

            if (matched) contact to bestScore else null
        }
        
        return matchResults
            .sortedWith(compareByDescending<Pair<Contact, Int>> { it.second }.thenBy { it.first.name })
            .map { it.first }
    }

    private fun findMatch(nameParts: List<String>, queryParts: List<String>): List<Int>? {
        val matchIndices = mutableListOf<Int>()
        var currentNameIdx = 0
        for (qPart in queryParts) {
            var found = false
            while (currentNameIdx < nameParts.size) {
                if (nameParts[currentNameIdx].startsWith(qPart)) {
                    matchIndices.add(currentNameIdx)
                    currentNameIdx++
                    found = true
                    break
                }
                currentNameIdx++
            }
            if (!found) return null
        }
        return matchIndices
    }

    private fun calculateScore(nameParts: List<String>, queryParts: List<String>, matchIndices: List<Int>): Int {
        var score = 0
        
        // Bonus for exact word matches
        for (i in queryParts.indices) {
            if (nameParts[matchIndices[i]] == queryParts[i]) {
                score += 100
            }
        }

        // Highest priority: Exact first word match
        if (nameParts[0] == queryParts[0]) {
            score += 1000
        }
        // High priority: Exact match of any matched word (if not the first word)
        else if (nameParts[matchIndices[0]] == queryParts[0]) {
            score += 500
        }
        // Medium priority: First word starts with query
        else if (nameParts[0].startsWith(queryParts[0])) {
            score += 200
        }
        
        // Penalty for match positions (prefer earlier matches)
        score -= matchIndices.sum() * 10
        
        return score
    }
}
