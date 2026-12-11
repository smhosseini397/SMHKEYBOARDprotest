package com.farshekashan.keyfarsi

import org.json.JSONObject

/**
 * Fully local n-gram predictor. It combines a small bundled phrase model with
 * the user's private bigram/trigram counts. No text or telemetry is sent online.
 */
internal object OfflinePredictionEngine {
    private val seedPhrases = listOf(
        // Persian everyday language and common sentence continuations.
        "من امروز به بازار رفتم", "من امروز خانه هستم", "من می‌خواهم بدانم", "من می‌خواهم بروم",
        "من می‌توانم کمک کنم", "من نمی‌دانم چه کنم", "من فکر می‌کنم که", "من به شما می‌گویم",
        "من از شما ممنونم", "من دوست دارم بخوانم", "من دوست دارم یاد بگیرم", "من برای شما فرستادم",
        "من در خانه هستم", "من در حال کار هستم", "من الان وقت ندارم", "من بعدا تماس می‌گیرم",
        "به نظر من این", "به نظر می‌رسد که", "به همین دلیل است", "به همین خاطر باید",
        "برای شما ارسال شد", "برای اطلاعات بیشتر تماس بگیرید", "برای من مهم است", "برای این کار باید",
        "اگر امکان دارد لطفا", "اگر می‌خواهید می‌توانم", "اگر سوالی دارید بپرسید", "اگر مشکلی وجود دارد",
        "سلام حال شما چطور است", "سلام خوبی امیدوارم خوب باشی", "خیلی ممنون از شما",
        "خواهش می‌کنم موفق باشید", "لطفا به من اطلاع دهید", "لطفا این مورد را بررسی کنید",
        "امروز هوا خیلی خوب است", "امروز می‌خواهم بروم", "فردا با شما تماس می‌گیرم",
        "این موضوع را بررسی می‌کنم", "این کار را انجام می‌دهم", "این گزینه را انتخاب کنید",
        "این فایل را ذخیره کن", "این برنامه را نصب کنید", "این کلمه درست است",
        "چه زمانی می‌توانید", "چه چیزی نیاز دارید", "چطور می‌توانم کمک کنم",
        "آیا امکان دارد که", "آیا می‌توانید لطفا", "آیا این مورد درست است",
        "من از این موضوع خوشحالم", "من به این موضوع علاقه دارم", "من هنوز تصمیم نگرفته ام",
        "در حال حاضر نمی‌توانم", "در صورت نیاز اطلاع دهید", "در این قسمت می‌توانید",
        "با توجه به شرایط فعلی", "با تشکر از همراهی شما", "با آرزوی موفقیت برای شما",
        "ممنون که اطلاع دادید", "خوشحال می‌شوم کمک کنم", "امیدوارم روز خوبی داشته باشید",
        "لطفا شماره تماس خود را", "سایز مورد نظر خود را", "قیمت این محصول چقدر است",
        "کیفیت این فرش بسیار خوب است", "فرش ماشینی کاشان با کیفیت",
        // English everyday phrases.
        "I am happy", "I am fine", "I am here", "I am ready", "I am sorry",
        "I have a question", "I have time", "I want to know", "I want to learn",
        "I want to go", "I need help", "I need more information", "I can help you",
        "I think that", "I think so", "I do not know", "I do not understand",
        "thank you very much", "thank you for your help", "how are you", "how are you doing",
        "what do you mean", "what do you think", "what is your name", "where are you",
        "please let me know", "please help me", "please send it", "please check this",
        "have a nice day", "have a good night", "see you later", "see you tomorrow",
        "good morning", "good evening", "good to know", "that is great",
        "this is important", "this is correct", "this is not working", "there is a problem",
        "if you want to", "if you need help", "let me know", "let me check",
        "I will call you", "I will send it", "I will try again", "I will be there",
        "it depends on", "it looks good", "it is possible", "it is not available",
        "one more thing", "for example", "in this case", "on the other hand"
    )

    private val staticModel: Pair<Map<String, Map<String, Int>>, Map<String, Map<String, Int>>> by lazy {
        val bigrams = linkedMapOf<String, MutableMap<String, Int>>()
        val trigrams = linkedMapOf<String, MutableMap<String, Int>>()
        seedPhrases.forEach { phrase ->
            val words = phrase.split(Regex("\\s+")).map(PersianSpellChecker::normalize).filter { it.isNotBlank() }
            for (i in 1 until words.size) {
                val next = words[i]
                val one = bigrams.getOrPut(words[i - 1]) { linkedMapOf() }
                one[next] = (one[next] ?: 0) + 1
                if (i >= 2) {
                    val key = "${words[i - 2]}\u001f${words[i - 1]}"
                    val two = trigrams.getOrPut(key) { linkedMapOf() }
                    two[next] = (two[next] ?: 0) + 1
                }
            }
        }
        bigrams to trigrams
    }

    fun nextWords(previousWords: List<String>, bigrams: JSONObject, trigrams: JSONObject, limit: Int = 3): List<String> {
        if (previousWords.isEmpty() || limit <= 0) return emptyList()
        val previous = PersianSpellChecker.normalize(previousWords.last())
        if (previous.isBlank()) return emptyList()
        val scores = linkedMapOf<String, Int>()
        val (staticBigrams, staticTrigrams) = staticModel

        if (previousWords.size >= 2) {
            val first = PersianSpellChecker.normalize(previousWords[previousWords.lastIndex - 1])
            val key = "$first\u001f$previous"
            staticTrigrams[key]?.forEach { (word, count) -> scores[word] = (scores[word] ?: 0) + count * 2 }
            val personalTrigram = trigrams.optJSONObject(key)
            if (personalTrigram != null) {
                val keys = personalTrigram.keys()
                while (keys.hasNext()) {
                    val word = keys.next()
                    val count = personalTrigram.optInt(word, 0).coerceAtLeast(0)
                    if (word.isNotBlank() && count > 0) scores[word] = (scores[word] ?: 0) + count * 5
                }
            }
        }

        staticBigrams[previous]?.forEach { (word, count) -> scores[word] = (scores[word] ?: 0) + count }
        val personalBigram = bigrams.optJSONObject(previous)
            ?: bigrams.optJSONObject(previousWords.last())
        if (personalBigram != null) {
            val keys = personalBigram.keys()
            while (keys.hasNext()) {
                val word = keys.next()
                val count = personalBigram.optInt(word, 0).coerceAtLeast(0)
                if (word.isNotBlank() && count > 0) scores[word] = (scores[word] ?: 0) + count
            }
        }
        return scores.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { it.key.length }
        ).take(limit).map { it.key }
    }
}
