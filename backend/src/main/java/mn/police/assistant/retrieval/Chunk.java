package mn.police.assistant.retrieval;

/**
 * One part of an article, as retrieval returns it. The components are read by
 * name from the columns {@link ChunkRepository} selects (chunk_id is chunkId,
 * and so on), so a component added here needs its column in every SELECT there.
 */
public record Chunk(String chunkId, String lawId, String article, String part,
                    String headingPath, String text, Integer lastAmendedYear,
                    double score) {

    Chunk withScore(double s) {
        return new Chunk(chunkId, lawId, article, part, headingPath, text,
                lastAmendedYear, s);
    }

    /**
     * Human-readable citation. Laws are cited as "14.7 дугаар зүйлийн 5
     * дахь хэсэг"; the ordinal (дугаар/дүгээр) follows vowel harmony, so
     * it is taken from heading_path where the ingest step preserved it
     * rather than guessed here. Замын хөдөлгөөний дүрэм is a Government
     * resolution with no зүйл at all — its clauses are cited by number.
     */
    public String citation() {
        String base;
        int z = headingPath == null ? -1 : headingPath.indexOf(" зүйл");
        if (z > 0) {
            base = headingPath.substring(0, z) + " зүйл";      // "14.7 дугаар зүйл"
        } else if ("durem".equals(lawId)) {
            base = "Замын хөдөлгөөний дүрмийн " + article;
        } else {
            base = article + " дугаар зүйл";
        }
        if (part == null || part.isBlank() || part.equals(article)) {
            return base;
        }
        return z > 0 ? base + "ийн " + part + " дахь хэсэг" : base;
    }
}
