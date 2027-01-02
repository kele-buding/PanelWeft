package org.panelweft.generation.store;

import java.util.List;

import org.panelweft.persistence.Migration;

/**
 * B-owned project schema. No page, draft, asset, receipt or other Core table belongs here.
 * The version is intentionally contiguous per module; persistence records the checksum.
 */
public final class GenerationSchema {
    private GenerationSchema() {}

    public static List<Migration> migrations() {
        return List.of(new Migration("generation", 1, List.of(
                """
                CREATE TABLE gen_task(
                    task_id TEXT PRIMARY KEY,
                    project_id TEXT NOT NULL,
                    submit_operation_id TEXT NOT NULL,
                    state TEXT NOT NULL CHECK(state IN
                        ('QUEUED','RUNNING','CANCELLING','CANCELLED','SUCCEEDED','FAILED','UNCERTAIN')),
                    plan_id TEXT,
                    plan_step_id TEXT,
                    shot_asset_id TEXT NOT NULL,
                    shot_version_id TEXT NOT NULL,
                    original_frame_asset_id TEXT,
                    original_frame_version_id TEXT,
                    endpoint_id TEXT NOT NULL,
                    endpoint_mode TEXT NOT NULL CHECK(endpoint_mode IN ('REAL','MOCK')),
                    endpoint_address TEXT,
                    endpoint_model TEXT NOT NULL,
                    config_revision INTEGER NOT NULL CHECK(config_revision>=0),
                    prompt TEXT NOT NULL CHECK(length(trim(prompt))>0),
                    params_count INTEGER CHECK(params_count IS NULL OR params_count>0),
                    params_width INTEGER CHECK(params_width IS NULL OR params_width>0),
                    params_height INTEGER CHECK(params_height IS NULL OR params_height>0),
                    params_aspect TEXT,
                    requested_count INTEGER CHECK(requested_count IS NULL OR requested_count>0),
                    available_count INTEGER NOT NULL DEFAULT 0 CHECK(available_count>=0),
                    percent INTEGER CHECK(percent IS NULL OR (percent BETWEEN 0 AND 100)),
                    can_query TEXT NOT NULL DEFAULT 'UNKNOWN'
                        CHECK(can_query IN ('YES','NO','UNKNOWN')),
                    can_cancel TEXT NOT NULL DEFAULT 'UNKNOWN'
                        CHECK(can_cancel IN ('YES','NO','UNKNOWN')),
                    current_attempt_no INTEGER NOT NULL DEFAULT 1 CHECK(current_attempt_no>0),
                    created_at TEXT NOT NULL,
                    confirmed_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL,
                    message TEXT,
                    UNIQUE(project_id,submit_operation_id),
                    CHECK((plan_id IS NULL)=(plan_step_id IS NULL)),
                    CHECK((original_frame_asset_id IS NULL)=(original_frame_version_id IS NULL)),
                    CHECK((params_width IS NULL)=(params_height IS NULL)),
                    CHECK(endpoint_mode='MOCK'
                        OR (endpoint_address IS NOT NULL AND length(trim(endpoint_address))>0)),
                    CHECK(length(trim(endpoint_model))>0)
                ) STRICT""",
                "CREATE INDEX gen_task_project_updated ON gen_task(project_id,updated_at)",
                "CREATE INDEX gen_task_project_state_updated ON gen_task(project_id,state,updated_at)",
                "CREATE INDEX gen_task_plan_step ON gen_task(plan_id,plan_step_id)",
                "CREATE INDEX gen_task_shot ON gen_task(shot_asset_id,shot_version_id)",
                "CREATE INDEX gen_task_original ON gen_task(original_frame_asset_id,original_frame_version_id)",
                """
                CREATE TABLE gen_task_input(
                    task_id TEXT NOT NULL REFERENCES gen_task(task_id),
                    ordinal INTEGER NOT NULL CHECK(ordinal>0),
                    asset_id TEXT NOT NULL,
                    version_id TEXT NOT NULL,
                    use_kind TEXT NOT NULL CHECK(use_kind IN ('SOURCE','CHARACTER','SCENE')),
                    position TEXT NOT NULL CHECK(length(trim(position))>0),
                    note TEXT,
                    PRIMARY KEY(task_id,ordinal),
                    UNIQUE(task_id,position)
                ) STRICT""",
                "CREATE INDEX gen_task_input_asset ON gen_task_input(asset_id,version_id)",
                """
                CREATE TABLE gen_attempt(
                    task_id TEXT NOT NULL REFERENCES gen_task(task_id),
                    attempt_no INTEGER NOT NULL CHECK(attempt_no>0),
                    phase TEXT NOT NULL CHECK(phase IN
                        ('PREPARED','PLAN_STARTING','READY_TO_SEND','SENDING',
                         'RESPONSE_RECEIVED','DELIVERING','CLOSED')),
                    remote_outcome TEXT NOT NULL CHECK(remote_outcome IN
                        ('NOT_SENT','ACCEPTED','SUCCEEDED','FAILED','CANCELLED','UNKNOWN')),
                    delivery_state TEXT NOT NULL CHECK(delivery_state IN
                        ('NOT_STARTED','RETRIEVING','READY','FAILED_RETRYABLE','UNRECOVERABLE')),
                    operation_id TEXT NOT NULL,
                    confirmed_at TEXT NOT NULL,
                    started_at TEXT,
                    finished_at TEXT,
                    external_job_id TEXT,
                    retry_of INTEGER CHECK(retry_of IS NULL OR retry_of>0),
                    error_code TEXT,
                    message TEXT,
                    fetch_failures INTEGER NOT NULL DEFAULT 0 CHECK(fetch_failures>=0),
                    plan_id TEXT,
                    plan_step_id TEXT,
                    plan_revision_seen INTEGER CHECK(plan_revision_seen IS NULL OR plan_revision_seen>=0),
                    start_feedback_operation_id TEXT,
                    ready_feedback_operation_id TEXT,
                    feedback_state TEXT NOT NULL DEFAULT 'NONE',
                    PRIMARY KEY(task_id,attempt_no),
                    UNIQUE(task_id,operation_id),
                    CHECK(retry_of IS NULL OR retry_of<attempt_no),
                    CHECK((plan_id IS NULL)=(plan_step_id IS NULL)),
                    CHECK(plan_id IS NOT NULL OR plan_revision_seen IS NULL)
                ) STRICT""",
                """
                CREATE TABLE gen_send_intent(
                    intent_id TEXT PRIMARY KEY,
                    client_lookup INTEGER NOT NULL CHECK(client_lookup IN (0,1)),
                    task_id TEXT NOT NULL,
                    attempt_no INTEGER NOT NULL,
                    call_no INTEGER NOT NULL CHECK(call_no>0),
                    mode TEXT NOT NULL CHECK(mode IN ('REAL','MOCK')),
                    endpoint_id TEXT NOT NULL,
                    model TEXT NOT NULL CHECK(length(trim(model))>0),
                    config_revision INTEGER NOT NULL CHECK(config_revision>=0),
                    payload_digest TEXT NOT NULL CHECK(length(trim(payload_digest))>0),
                    state TEXT NOT NULL CHECK(state IN
                        ('PREPARED','SENDING','CONFIRMED_NOT_SENT','CONFIRMED_SENT','UNKNOWN')),
                    send_evidence TEXT NOT NULL CHECK(send_evidence IN
                        ('NOT_STARTED','TRANSPORT_NOT_CALLED','PROVIDER_RESPONSE','PROVIDER_RECORD','UNKNOWN')),
                    created_at TEXT NOT NULL,
                    dispatch_started_at TEXT,
                    confirmed_at TEXT,
                    error_code TEXT,
                    message TEXT,
                    UNIQUE(task_id,attempt_no,call_no),
                    FOREIGN KEY(task_id,attempt_no) REFERENCES gen_attempt(task_id,attempt_no)
                ) STRICT""",
                "CREATE INDEX gen_send_intent_state ON gen_send_intent(state)",
                """
                CREATE TABLE gen_call(
                    call_id TEXT PRIMARY KEY,
                    intent_id TEXT NOT NULL UNIQUE REFERENCES gen_send_intent(intent_id),
                    task_id TEXT NOT NULL,
                    attempt_no INTEGER NOT NULL,
                    call_no INTEGER NOT NULL CHECK(call_no>0),
                    mode TEXT NOT NULL CHECK(mode IN ('REAL','MOCK')),
                    endpoint_id TEXT NOT NULL,
                    model TEXT NOT NULL CHECK(length(trim(model))>0),
                    sent_evidence TEXT NOT NULL CHECK(sent_evidence IN ('PROVIDER_RESPONSE','PROVIDER_RECORD')),
                    remote_outcome TEXT NOT NULL CHECK(remote_outcome IN
                        ('ACCEPTED','SUCCEEDED','FAILED','CANCELLED','UNKNOWN')),
                    provider_request_id TEXT,
                    http_status INTEGER CHECK(http_status IS NULL OR (http_status BETWEEN 100 AND 599)),
                    error_code TEXT,
                    started_at TEXT NOT NULL,
                    remote_ack_at TEXT,
                    ended_at TEXT,
                    input_tokens INTEGER CHECK(input_tokens IS NULL OR input_tokens>=0),
                    output_tokens INTEGER CHECK(output_tokens IS NULL OR output_tokens>=0),
                    total_tokens INTEGER CHECK(total_tokens IS NULL OR total_tokens>=0),
                    reported_image_count INTEGER CHECK(reported_image_count IS NULL OR reported_image_count>=0),
                    cost_amount TEXT,
                    currency TEXT,
                    usage_source TEXT NOT NULL DEFAULT 'UNKNOWN',
                    UNIQUE(task_id,attempt_no,call_no),
                    FOREIGN KEY(task_id,attempt_no) REFERENCES gen_attempt(task_id,attempt_no),
                    CHECK(cost_amount IS NULL OR currency IS NOT NULL)
                ) STRICT""",
                "CREATE INDEX gen_call_task_started ON gen_call(task_id,started_at)",
                """
                CREATE TABLE gen_candidate(
                    candidate_id TEXT PRIMARY KEY,
                    task_id TEXT NOT NULL,
                    attempt_no INTEGER NOT NULL,
                    ordinal INTEGER NOT NULL CHECK(ordinal>0),
                    state TEXT NOT NULL CHECK(state IN
                        ('EXPECTED','DOWNLOADING','TEMP_READY','PREPARING','RETAIN_PENDING',
                         'AVAILABLE','UNREADABLE','RETAIN_FAILED','ADOPTED','CLEANED','REJECTED')),
                    external_item_id TEXT,
                    temp_ref TEXT,
                    downloaded_sha256 TEXT,
                    byte_size INTEGER CHECK(byte_size IS NULL OR byte_size>=0),
                    fetch_attempt_count INTEGER NOT NULL DEFAULT 0 CHECK(fetch_attempt_count>=0),
                    last_fetch_error TEXT,
                    media TEXT CHECK(media IS NULL OR media IN ('PNG','JPEG')),
                    width INTEGER CHECK(width IS NULL OR width>0),
                    height INTEGER CHECK(height IS NULL OR height>0),
                    access TEXT CHECK(access IS NULL OR access IN
                        ('AVAILABLE','MISSING','DENIED','CORRUPT','UNCHECKED')),
                    resource_id TEXT,
                    preparation_id TEXT,
                    revision INTEGER NOT NULL DEFAULT 0 CHECK(revision>=0),
                    retain_operation_id TEXT,
                    adopt_operation_id TEXT,
                    adopted_asset_id TEXT,
                    adopted_version_id TEXT,
                    cleanup_operation_id TEXT,
                    created_at TEXT NOT NULL,
                    retained_at TEXT,
                    adopted_at TEXT,
                    cleaned_at TEXT,
                    message TEXT,
                    UNIQUE(task_id,attempt_no,ordinal),
                    CHECK((width IS NULL)=(height IS NULL)),
                    CHECK((adopted_asset_id IS NULL)=(adopted_version_id IS NULL)),
                    FOREIGN KEY(task_id,attempt_no) REFERENCES gen_attempt(task_id,attempt_no)
                ) STRICT""",
                "CREATE INDEX gen_candidate_task_attempt ON gen_candidate(task_id,attempt_no)",
                "CREATE INDEX gen_candidate_resource ON gen_candidate(resource_id)",
                "CREATE INDEX gen_candidate_state ON gen_candidate(state)")),
                new Migration("generation", 2, List.of(
                        "ALTER TABLE gen_candidate ADD COLUMN preparation_session TEXT")),
                new Migration("generation", 3, List.of(
                        """
                        CREATE TABLE gen_remote_image(
                            candidate_id TEXT PRIMARY KEY REFERENCES gen_candidate(candidate_id),
                            source_url TEXT NOT NULL CHECK(length(trim(source_url))>0),
                            media TEXT NOT NULL CHECK(media IN ('PNG','JPEG')),
                            fetch_attempt_count INTEGER NOT NULL DEFAULT 0
                                CHECK(fetch_attempt_count>=0),
                            last_fetch_error TEXT,
                            created_at TEXT NOT NULL,
                            fetched_at TEXT
                        ) STRICT""")),
                new Migration("generation", 4, List.of(
                        "ALTER TABLE gen_remote_image ADD COLUMN fetch_claim TEXT")),
                new Migration("generation", 5, List.of(PlanFeedback.SCHEMA, PlanReplacements.SCHEMA)),
                // SQLite cannot extend a CHECK in place. Only replace the B-owned leaf table.
                new Migration("generation", 6, List.of(
                """
                CREATE TABLE gen_task_input_v6(
                    task_id TEXT NOT NULL REFERENCES gen_task(task_id),
                    ordinal INTEGER NOT NULL CHECK(ordinal>0),
                    asset_id TEXT NOT NULL,
                    version_id TEXT NOT NULL,
                    use_kind TEXT NOT NULL CHECK(use_kind IN ('SOURCE','CHARACTER','SCENE','PROP')),
                    position TEXT NOT NULL CHECK(length(trim(position))>0),
                    note TEXT,
                    PRIMARY KEY(task_id,ordinal),
                    UNIQUE(task_id,position)
                ) STRICT""",
                "INSERT INTO gen_task_input_v6 SELECT task_id,ordinal,asset_id,version_id,use_kind,position,note FROM gen_task_input",
                "DROP TABLE gen_task_input",
                "ALTER TABLE gen_task_input_v6 RENAME TO gen_task_input",
                "CREATE INDEX gen_task_input_asset ON gen_task_input(asset_id,version_id)")));
    }
}
