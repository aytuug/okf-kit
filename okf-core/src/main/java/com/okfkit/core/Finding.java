package com.okfkit.core;

/**
 * Doğrulamada bulunan tek bir sorun.
 *
 * @param severity ERROR ya da WARNING
 * @param rule     kural kimliği: OKF-S* (spec), OKF-T* (ekip kuralı), OKF-D* (kayma/drift)
 * @param file     paket köküne göre dosya yolu, ör. /integrations/inventory-api.md
 * @param message  insanın okuyacağı açıklama (Türkçe)
 */
public record Finding(Severity severity, String rule, String file, String message) {

    public enum Severity { ERROR, WARNING }

    @Override
    public String toString() {
        return "[OKF] %-7s %-7s %s: %s".formatted(severity, rule, file, message);
    }
}
