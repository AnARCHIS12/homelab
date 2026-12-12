'use strict';

const test = require('node:test');
const assert = require('node:assert');
const { asksToWeaken, showsNameRefusal, diffWeakens } = require('./security-triage.js');

test('closes requests to weaken security', () => {
    for (const text of [
        'Please add an option to trust all certificates',
        'Could you disable SSL verification for local servers?',
        'Add a toggle to ignore certificate errors',
        'Please allow self-signed certificates with any name',
        'Can you allow HTTP by default',
        'Merci de désactiver la vérification du certificat',
    ]) assert.ok(asksToWeaken('', text), text);
});

test('leaves ordinary reports open', () => {
    for (const text of [
        'Hostname 192.168.1.104 not verified: certificate: sha256/x',
        'The app crashes on startup after restoring a backup of an http:// service',
        'My self-signed certificate fingerprint is refused since 1.6.7',
        'HTTPS certificate\n\nSelf-signed',
        'Please add support for Immich',
    ]) assert.ok(!asksToWeaken('', text), text);
});

test('recognizes an intended refusal from its log line only', () => {
    assert.ok(showsNameRefusal('', 'WARN ErrorHandler: Handling error (Hostname 192.168.1.104 not verified:'));
    assert.ok(!showsNameRefusal('', 'The app crashes and the hostname is not resolved'));
    assert.ok(!showsNameRefusal('', 'My self-signed certificate fingerprint is refused'));
});

test('flags pull requests that weaken TLS, not their tests or docs', () => {
    const patch = '+ builder.hostnameVerifier { _, _ -> true }';
    assert.ok(diffWeakens([{ filename: 'app/src/main/java/Net.kt', patch }]));
    assert.ok(!diffWeakens([{ filename: 'app/src/test/java/NetTest.kt', patch }]));
    assert.ok(!diffWeakens([{ filename: 'README.md', patch }]));
    assert.ok(!diffWeakens([{ filename: 'app/src/main/java/Net.kt', patch: '- builder.hostnameVerifier { _, _ -> true }' }]));
});
