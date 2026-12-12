'use strict';

// Detects explicit requests to weaken security, so they can be closed automatically.
// Kept deliberately narrow: a bug report that merely mentions a certificate or HTTP must stay open.

const ASK = /\b(please|pls|can you|could you|would you|add(ing)?|an? (option|toggle|switch|checkbox|button|setting)|feature request|ajout(er|ez)|option pour|pouvez[- ]vous|merci de)\b/i;

// Unambiguous: asking for this is always declined.
const ALWAYS = [
    /\btrust(ing)? all (ssl |tls )?cert/i,
    /\baccept(ing)? (any|all) (ssl |tls )?cert/i,
    /\b(ignore|skip|bypass|disable|turn off) (the )?(ssl|tls|certificate|cert|hostname|host name)[ -]?(name )?(error|errors|verification|validation|check|checks|checking|pinning)\b/i,
    /\btrust anyway\b/i,
    /\b(allow|enable) (plain |unencrypted )?http (by default|for (all|every))/i,
    /\b(accepter|faire confiance [àa]) (tous les|n'importe quel) certificat/i,
    /\b(ignorer|d[ée]sactiver) la (v[ée]rification|validation) (du |des )?(certificat|ssl|tls|nom)/i,
];

// Declined only when phrased as a request: these words also appear in legitimate bug reports.
const WHEN_ASKED = [
    /\b(allow|accept|trust|support|ignore)\b[^.\n]{0,40}\b(self[- ]?signed|invalid|untrusted|expired|mismatched)\b/i,
    /\b(autoriser|accepter)\b[^.\n]{0,40}\b(auto[- ]?sign[ée]|invalide|expir[ée])/i,
];

// Added lines of a pull request that weaken TLS or cleartext protection.
const CODE = [
    /hostnameVerifier\s*[({=]/,
    /\bcheckServerTrusted\b/,
    /trust[-_]?all/i,
    /usesCleartextTraffic\s*=\s*"true"/,
    /certificates\s+src\s*=\s*"user"/,
];

// The log line of a certificate that does not contain the address used: the refusal is intended.
const NAME_REFUSAL = /\bHostname \S+ not verified\b/;

function showsNameRefusal(title, body) {
    return NAME_REFUSAL.test(`${title || ''}\n${body || ''}`);
}

function asksToWeaken(title, body) {
    const text = `${title || ''}\n${body || ''}`;
    if (ALWAYS.some((pattern) => pattern.test(text))) return true;
    // The request wording and the weakening must be in the same sentence or line.
    return text
        .split(/(?<=[.!?])\s+|\n+/)
        .some((part) => ASK.test(part) && WHEN_ASKED.some((pattern) => pattern.test(part)));
}

function diffWeakens(files) {
    return files
        .filter((file) => !/(^|\/)(test|androidTest)\//.test(file.filename) && !/\.(md|txt)$/i.test(file.filename))
        .some((file) => (file.patch || '')
            .split('\n')
            .filter((line) => line.startsWith('+'))
            .some((line) => CODE.some((pattern) => pattern.test(line))));
}

module.exports = { asksToWeaken, showsNameRefusal, diffWeakens };
