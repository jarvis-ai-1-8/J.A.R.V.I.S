package com.jarvis.app.util

import java.util.Locale

object FamilyKnowledge {

    private const val FULL_TREE =
        "Your family tree: Grandfather Neelaya and grandmother Laxmi Amma have five children. " +
            "First, your mother Eswaramma, married to your father Govind Reddy, and their child is you, Balaram Reddy, known as Pandu. " +
            "Second, Asirinaidu, your Maya, married to Laxmi, your Bhappa, and their daughters are Ramya and Gowthami. " +
            "Third, Appiyyamma, your Pinni, married to Ramu, your Babai, and their children are Sathish and Bhavani. " +
            "Fourth, Appalasuri, your 2nd Pinni, married to Shankar, your 2nd Babai, and their children are Divya and Akshaya. " +
            "Fifth, Koti, your 2nd Maya, married to Santoshi, whom you call Akka, and their sons are Kuswanth and Rohit."

    private val familyWords = listOf(
        "family", "family tree", "kutumbam", "relatives", "bandhuvulu", "inti vishayalu"
    )

    fun answer(query: String): String? {
        val q = query.lowercase(Locale.ROOT).trim()
        if (q.isBlank()) return null

        if (familyWords.any { q.contains(it) }) return FULL_TREE
        if (hasAny(q, "కుటుంబం", "కుటుంబ", "బంధువులు", "ఫ్యామిలీ")) return FULL_TREE

        if (hasAny(q, "పుట్టినరోజు", "పుట్టిన రోజు", "పుట్టిన తేదీ", "బర్త్‌డే")) {
            return "Your birthday is 18 December 2009."
        }
        if (hasAny(q, "నా పేరు", "నేను ఎవరు", "నా పేరేంటి", "పందు")) {
            return "You are Balaram Reddy, and your family calls you Pandu."
        }
        if (hasAny(q, "అమ్మమ్మ", "నానమ్మ", "లక్ష్మి అమ్మ")) {
            return "Your grandmother is Laxmi Amma."
        }
        if (hasAny(q, "తాతయ్య", "తాత", "నీలయ్య")) {
            return "Your grandfather is Neelaya."
        }
        if (hasAny(q, "అమ్మ", "ఈశ్వరమ్మ", "ఎస్వరమ్మ")) {
            return "Your mother is Eswaramma. Your father is Govind Reddy, and you are their child."
        }
        if (hasAny(q, "నాన్న", "గోవింద్", "గోవింద")) {
            return "Your father is Govind Reddy. Your mother is Eswaramma, and you are their child."
        }
        if (hasAny(q, "అసిరినాయుడు", "అసిరి నాయుడు")) {
            return "Asirinaidu is your Maya, your mother's brother. His wife is Laxmi, your Bhappa. Their daughters are Ramya and Gowthami."
        }
        if (hasAny(q, "అప్పియ్యమ్మ", "అప్పియమ్మ")) {
            return "Appiyyamma is your Pinni, your mother's sister. Her husband is Ramu, your Babai. Their children are Sathish and Bhavani."
        }
        if (hasAny(q, "అప్పలసూరి", "అప్పల సూరి")) {
            return "Appalasuri is your 2nd Pinni, your mother's sister. Her husband is Shankar, your 2nd Babai. Their children are Divya and Akshaya."
        }
        if (hasAny(q, "కోటి")) {
            return "Koti is your 2nd Maya, your mother's brother. His wife is Santoshi, whom you call Akka. Their sons are Kuswanth and Rohit."
        }
        if (hasAny(q, "సంతోషి", "అక్క")) {
            return "Santoshi is Koti's wife. She is your Maya's wife, and you call her Akka. Her sons are Kuswanth and Rohit."
        }
        if (hasAny(q, "రాము")) {
            return "Ramu is your Babai, Appiyyamma's husband. Their children are Sathish and Bhavani."
        }
        if (hasAny(q, "శంకర్")) {
            return "Shankar is your 2nd Babai, Appalasuri's husband. Their children are Divya and Akshaya."
        }
        if (hasAny(q, "రమ్య")) {
            return "Ramya is the daughter of Asirinaidu and Laxmi. Her sister is Gowthami."
        }
        if (hasAny(q, "గౌతమి")) {
            return "Gowthami is the daughter of Asirinaidu and Laxmi. Her sister is Ramya."
        }
        if (hasAny(q, "సతీష్", "సతీశ్")) {
            return "Sathish is the son of Appiyyamma and Ramu. His sister is Bhavani."
        }
        if (hasAny(q, "భవాని")) {
            return "Bhavani is the daughter of Appiyyamma and Ramu. Her brother is Sathish."
        }
        if (hasAny(q, "దివ్య")) {
            return "Divya is the daughter of Appalasuri and Shankar. Her sister is Akshaya."
        }
        if (hasAny(q, "అక్షయ")) {
            return "Akshaya is the daughter of Appalasuri and Shankar. Her sister is Divya."
        }
        if (hasAny(q, "కుస్వంత్", "కుశ్వంత్")) {
            return "Kuswanth is the son of Koti and Santoshi. His brother is Rohit."
        }
        if (hasAny(q, "రోహిత్")) {
            return "Rohit is the son of Koti and Santoshi. His brother is Kuswanth."
        }
        if (hasAny(q, "లక్ష్మి", "భాప")) {
            return "Laxmi is Asirinaidu's wife, your Bhappa. Their daughters are Ramya and Gowthami. Your grandmother is Laxmi Amma."
        }

        if (hasAny(q, "birthday", "puttina roju", "bday", "date of birth", "dob")) {
            return "Your birthday is 18 December 2009."
        }
        if (hasAny(q, "my name", "na peru", "who am i", "nenevaru", "pandu")) {
            return "You are Balaram Reddy, and your family calls you Pandu."
        }

        if (hasAny(q, "grandfather", "grandpa", "tata", "neelaya")) {
            return "Your grandfather is Neelaya."
        }
        if (hasAny(q, "grandmother", "grandma", "nayanamma", "laxmi amma")) {
            return "Your grandmother is Laxmi Amma."
        }
        if (hasAny(q, "mother", "mom", "mummy", "amma", "eswaramma")) {
            return "Your mother is Eswaramma. Your father is Govind Reddy, and you are their child."
        }
        if (hasAny(q, "father", "dad", "papa", "nanna", "govind")) {
            return "Your father is Govind Reddy. Your mother is Eswaramma, and you are their child."
        }
        if (hasAny(q, "asirinaidu", "asiri naidu")) {
            return "Asirinaidu is your Maya, your mother's brother. His wife is Laxmi, your Bhappa. Their daughters are Ramya and Gowthami."
        }
        if (hasAny(q, "appiyyamma", "appiyamma")) {
            return "Appiyyamma is your Pinni, your mother's sister. Her husband is Ramu, your Babai. Their children are Sathish and Bhavani."
        }
        if (hasAny(q, "appalasuri", "appala suri")) {
            return "Appalasuri is your 2nd Pinni, your mother's sister. Her husband is Shankar, your 2nd Babai. Their children are Divya and Akshaya."
        }
        if (hasAny(q, "koti")) {
            return "Koti is your 2nd Maya, your mother's brother. His wife is Santoshi, whom you call Akka. Their sons are Kuswanth and Rohit."
        }
        if (hasAny(q, "santoshi")) {
            return "Santoshi is Koti's wife. She is your Maya's wife, and you call her Akka. Her sons are Kuswanth and Rohit."
        }
        if (hasAny(q, "ramu")) {
            return "Ramu is your Babai, Appiyyamma's husband. Their children are Sathish and Bhavani."
        }
        if (hasAny(q, "shankar")) {
            return "Shankar is your 2nd Babai, Appalasuri's husband. Their children are Divya and Akshaya."
        }
        if (hasAny(q, "ramya")) {
            return "Ramya is the daughter of Asirinaidu and Laxmi. Her sister is Gowthami."
        }
        if (hasAny(q, "gowthami", "gauthami")) {
            return "Gowthami is the daughter of Asirinaidu and Laxmi. Her sister is Ramya."
        }
        if (hasAny(q, "sathish", "satish")) {
            return "Sathish is the son of Appiyyamma and Ramu. His sister is Bhavani."
        }
        if (hasAny(q, "bhavani")) {
            return "Bhavani is the daughter of Appiyyamma and Ramu. Her brother is Sathish."
        }
        if (hasAny(q, "divya")) {
            return "Divya is the daughter of Appalasuri and Shankar. Her sister is Akshaya."
        }
        if (hasAny(q, "akshaya")) {
            return "Akshaya is the daughter of Appalasuri and Shankar. Her sister is Divya."
        }
        if (hasAny(q, "kuswanth", "kuswant", "kushwanth")) {
            return "Kuswanth is the son of Koti and Santoshi. His brother is Rohit."
        }
        if (hasAny(q, "rohit")) {
            return "Rohit is the son of Koti and Santoshi. His brother is Kuswanth."
        }
        if (hasAny(q, "laxmi", "lakshmi", "bhappa")) {
            return "Laxmi is Asirinaidu's wife, your Bhappa. Their daughters are Ramya and Gowthami. Your grandmother is Laxmi Amma."
        }

        return null
    }

    private fun hasAny(text: String, vararg keywords: String): Boolean =
        keywords.any { keyword ->
            if (keyword.any { it == ' ' }) text.contains(keyword)
            else Regex("(?<![a-z])${Regex.escape(keyword)}(?![a-z])").containsMatchIn(text)
        }
}
