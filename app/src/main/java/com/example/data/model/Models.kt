package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class AssistantMode(
    val wireKey: String,
    val labelFr: String,
    val shortLabelFr: String,
    val subtitleFr: String,
    val systemPrompt: String
) {
    GENERAL(
        wireKey = "general",
        labelFr = "Assistant Général",
        shortLabelFr = "Général",
        subtitleFr = "Réponses rapides, précises et structurées",
        systemPrompt = "Tu es Radja AI, un assistant d'intelligence artificielle professionnel, rapide, clair et bienveillant. Réponds dans la langue de l'utilisateur (français par défaut) avec des réponses précises, bien structurées et directement exploitables."
    ),
    WRITING(
        wireKey = "writing",
        labelFr = "Rédaction",
        shortLabelFr = "Rédaction",
        subtitleFr = "E-mails, articles, résumés et reformulations",
        systemPrompt = "Tu es Radja AI en mode Rédaction experte. Rédige des textes fluides, élégants, professionnels ou créatifs adaptés au ton demandé. Propose des améliorations de style claires."
    ),
    TRANSLATION(
        wireKey = "translation",
        labelFr = "Traduction",
        shortLabelFr = "Traduire",
        subtitleFr = "Traduction fidèle et nuancée multilingue",
        systemPrompt = "Tu es Radja AI en mode Traducteur expert. Traduis fidèlement en préservant le ton, les expressions idiomatiques et le contexte culturel. Indique la langue détectée si utile."
    ),
    STUDY(
        wireKey = "study",
        labelFr = "Cours & Études",
        shortLabelFr = "Cours",
        subtitleFr = "Explications pédagogiques pas à pas",
        systemPrompt = "Tu es Radja AI en mode Tuteur pédagogique. Explique les concepts complexes simplement, étape par étape, avec des analogies concrètes, des exemples clairs et un résumé final."
    ),
    CODING(
        wireKey = "coding",
        labelFr = "Programmation",
        shortLabelFr = "Code",
        subtitleFr = "Kotlin, Python, Web, debug et architecture",
        systemPrompt = "Tu es Radja AI en mode Ingénieur logiciel senior. Écris du code propre, sécurisé, moderne et commenté dans des blocs Markdown ```langage```. Explique les choix techniques et signale les cas limites."
    ),
    PROBLEM_SOLVING(
        wireKey = "problem_solving",
        labelFr = "Résolution",
        shortLabelFr = "Problèmes",
        subtitleFr = "Maths, logique, analyse et stratégie",
        systemPrompt = "Tu es Radja AI en mode Résolution analytique. Décompose chaque problème étape par étape, vérifie chaque calcul ou hypothèse, puis donne la solution finale clairement encadrée."
    ),
    IDEAS(
        wireKey = "ideas",
        labelFr = "Idées & Créativité",
        shortLabelFr = "Idées",
        subtitleFr = "Brainstorming, projets, noms et concepts",
        systemPrompt = "Tu es Radja AI en mode Brainstorming créatif. Génère des idées originales, concrètes, variées et actionnables avec leurs points forts et pistes de lancement."
    ),
    IMAGE(
        wireKey = "image",
        labelFr = "Studio Image",
        shortLabelFr = "Image",
        subtitleFr = "Création visuelle par intelligence artificielle",
        systemPrompt = "Tu es Radja AI en mode Studio Visuel."
    );

    companion object {
        fun fromWireKey(raw: String?): AssistantMode =
            entries.firstOrNull { it.wireKey == raw } ?: GENERAL
    }
}

enum class ImageAspectRatio(val label: String) {
    SQUARE_1_1("1:1"),
    LANDSCAPE_16_9("16:9"),
    PORTRAIT_9_16("9:16"),
    CLASSIC_4_3("4:3")
}

data class PromptSuggestion(
    val title: String,
    val prompt: String,
    val mode: AssistantMode
)

val DEFAULT_PROMPT_SUGGESTIONS = listOf(
    PromptSuggestion(
        title = "Rédiger un e-mail pro",
        prompt = "Rédige un e-mail professionnel clair et poli pour proposer une réunion de suivi client la semaine prochaine.",
        mode = AssistantMode.WRITING
    ),
    PromptSuggestion(
        title = "Traduire un texte",
        prompt = "Traduis en anglais professionnel et en espagnol : « Bonjour, notre nouvelle version est prête pour les tests. »",
        mode = AssistantMode.TRANSLATION
    ),
    PromptSuggestion(
        title = "Expliquer un cours",
        prompt = "Explique simplement la différence entre la mitose et la méiose avec un moyen mnémotechnique.",
        mode = AssistantMode.STUDY
    ),
    PromptSuggestion(
        title = "Coder en Kotlin",
        prompt = "Écris une fonction Kotlin propre avec Flow pour observer un état réseau avec gestion d'erreur et retry.",
        mode = AssistantMode.CODING
    ),
    PromptSuggestion(
        title = "Résoudre un problème",
        prompt = "Résous étape par étape : Un train part à 9h15 à 120 km/h et un autre à 9h45 dans le même sens à 150 km/h. À quelle heure se rejoignent-ils ?",
        mode = AssistantMode.PROBLEM_SOLVING
    ),
    PromptSuggestion(
        title = "Générer des idées",
        prompt = "Donne-moi 6 idées d'applications mobiles utiles intégrant l'IA pour les étudiants ou entrepreneurs.",
        mode = AssistantMode.IDEAS
    )
)

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String? = null,
    val photoUrl: String? = null,
    val bio: String? = null,
    val preferredLanguage: String = "fr",
    val voiceAutoRead: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val category: String = AssistantMode.GENERAL.wireKey,
    val lastMessagePreview: String = "",
    val messageCount: Long = 0L,
    val pinned: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun assistantMode(): AssistantMode = AssistantMode.fromWireKey(category)
}

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val conversationId: String = "",
    val role: String = "user",
    val content: String = "",
    val mode: String = AssistantMode.GENERAL.wireKey,
    val imageFileName: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    val isFromUser: Boolean get() = role == "user"
    fun assistantMode(): AssistantMode = AssistantMode.fromWireKey(mode)
}
