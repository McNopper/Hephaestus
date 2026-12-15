package com.opencode.ide.client.model;

/**
 * One stored credential of an opencode server ({@code GET /api/credential} {@code
 * [credential.list]}, T-288) - the typed view the credential manager lists, relabels, activates and
 * removes. All four fields are required by the wire schema ({@code Credential.Entry}).
 *
 * <p>Consumed fields only, and deliberately NOT the secret: the wire entry also carries a {@code
 * value} object (the live OAuth/key material itself, e.g. refresh and access tokens). It is the
 * credential's payload, nothing this surface renders or edits - the parser never maps it, so the
 * secret material is never copied into a client-side model, a log line or a test fixture (D-004
 * posture: fixtures carry placeholders, sources carry no secret).
 *
 * @param id the credential id ({@code cred_...}) - the address every management verb acts on
 * @param integrationID the integration the credential authenticates (the catalog id the
 *     Integrations dialog connects)
 * @param label the human-readable label the rename verb edits
 * @param active whether this credential is the integration's active one (the activate verb's target
 *     state)
 */
public record CredentialSummary(String id, String integrationID, String label, boolean active) {}
