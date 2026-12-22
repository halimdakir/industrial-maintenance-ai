package io.github.halimdakir.maintenance;

record TrustedIdentity(String issuer, String subject) {
    TrustedIdentity {
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("Invalid identity.");
        }
    }

    @Override
    public String toString() {
        return "TrustedIdentity[redacted]";
    }
}
