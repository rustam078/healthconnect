package in.healthconnect.ai.intent.flow.config;

// SELECT step user ko option kaise deta:
// SUGGEST -> pehle ek best option recommend karo (symptom se), user haan/na kare (jaise specialty step).
// CHOOSE  -> seedha poori list dikhao, user khud chune (jaise doctor list, timing list).
// Code sirf SUGGEST check karta; CHOOSE wahi "default" behaviour hai (mode != SUGGEST) - config me likhne
// se flow JSON saaf rehta ki ye plain list-select hai.
public enum SelectMode {
    SUGGEST,
    CHOOSE
}