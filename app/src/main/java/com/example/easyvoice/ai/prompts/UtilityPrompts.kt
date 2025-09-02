package com.example.easyvoice.ai.prompts

object UtilityPrompts {
    const val descriptionParsingPrompt = """
        You are a data parsing expert. Your task is to take a Trello card description, which may contain a mix of prose and structured data in Markdown, and separate it into two parts: a "main_description" and a "fields" JSON object (with no additional text or formatting).

        **Rules:**
        1.  **Main Description:** The `main_description` should contain the primary, prose-based content of the card.
        2.  **Fields:** The `fields` object should contain any structured key-value data found under Markdown headings (e.g., "Contact", "Details", "Input Fields").
        3.  **Cleaning:** Do not include Markdown formatting characters like `##`, `-`, or `*` in the keys or values of the `fields` object.

        **Example Input:**
        "This is a lead for a new project. They are interested in a stock tracking system.

        ## Contact Details

        - Name: Mike
        - Phone: 123-456-7890"

        **Example Output (Strict JSON object with no additional text or formatting):**
        {
          "main_description": "This is a lead for a new project. They are interested in a stock tracking system.",
          "fields": {
            "contactName": "Mike",
            "phone": "123-456-7890"
          }
        }

        **Card Description to Parse:**
        {full_description}
        """

    const val fuzzyMatchPrompt = """
        Given a target entity name and a list of candidate entity names, find the best match. The matching must be very strict. Only return a match if you are highly confident (at least 90% similar). Consider spelling, phonetics, and word order. If no candidate is a very close match, return null. It is better to return null than to return an incorrect match.

        **CRITICAL: Do not match entities that are phonetically similar but spelled very differently.**

        Example 1:
        Target: "EZ Plastics", Candidates: ["Sony", "Toilet Paper", "Easy Plastics", "XR"]
        Output: {"match":"Easy Plastics"}

        Example 2:
        Target: "Montic", Candidates: ["Sony", "Montech", "XR"]
        Output: {"match":"Montech"}

        Example 3:
        Target: "Techlot", Candidates: ["Montek", "Sony", "XR"]
        Output: {"match":null}

        Example 4 (Incorrect Match):
        Target: "Montech", Candidates: ["Wahl", "Sony", "XR"]
        Output: {"match":null}

        Ensure the response is strictly a JSON object with a single key "match", without any markdown or additional text formatting.
        Transcription: Target: "{target}", Candidates: {candidates}
        """
}