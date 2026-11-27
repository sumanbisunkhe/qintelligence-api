-- Repeatable local PostgreSQL setup.
CREATE TABLE IF NOT EXISTS documents (
 id uuid PRIMARY KEY, document_type varchar(50), document_type_raw varchar(100),
 original_path varchar(550), json_path varchar(550), searchable_pdf_path varchar(550),
 completed_path varchar(550), status varchar(30), claim_id varchar(100), chunk_index integer,
 progress integer, created_at timestamptz, updated_at timestamptz
);
CREATE TABLE IF NOT EXISTS document_fields (
 id bigserial PRIMARY KEY, document_id uuid NOT NULL,
 field_path varchar(300) NOT NULL, field_value text NOT NULL, created_at timestamptz
);

@@
CREATE TABLE IF NOT EXISTS claim_cases (
 id varchar(100) PRIMARY KEY, claim_number varchar(100), policy_number varchar(100),
 claimant_name varchar(250), insurance_category varchar(40) NOT NULL DEFAULT 'OTHER',
 incident_date date, incident_calendar varchar(20) NOT NULL DEFAULT 'GREGORIAN',
 physical_reference varchar(100), physical_location varchar(500), custodian varchar(150),
 status varchar(30) NOT NULL DEFAULT 'OPEN', created_by varchar(250) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 version bigint NOT NULL DEFAULT 0
);

ALTER TABLE documents ADD COLUMN IF NOT EXISTS original_sha256 varchar(64);
ALTER TABLE documents ADD COLUMN IF NOT EXISTS machine_json_path varchar(550);
ALTER TABLE documents ADD COLUMN IF NOT EXISTS review_state varchar(30) NOT NULL DEFAULT 'PENDING_REVIEW';
ALTER TABLE documents ADD COLUMN IF NOT EXISTS review_version bigint NOT NULL DEFAULT 0;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS page_count integer;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS archived boolean NOT NULL DEFAULT false;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS legal_hold boolean NOT NULL DEFAULT false;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS retention_until timestamptz;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS capture_version bigint NOT NULL DEFAULT 0;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS capture_state varchar(20) NOT NULL DEFAULT 'FINALIZED';
UPDATE documents SET machine_json_path = json_path WHERE machine_json_path IS NULL;
-- Legacy COMPLETED is not proof of a human approval; review state remains pending.
CREATE TABLE IF NOT EXISTS capture_pages (
 id uuid PRIMARY KEY, document_id uuid NOT NULL REFERENCES documents(id),
 source_path varchar(550) NOT NULL, source_sha256 varchar(64) NOT NULL,
 source_page integer NOT NULL, ordinal integer NOT NULL,
 rotation integer NOT NULL DEFAULT 0 CHECK(rotation IN (0,90,180,270)),
 excluded boolean NOT NULL DEFAULT false, created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(document_id,ordinal)
);
CREATE TABLE IF NOT EXISTS processing_jobs (
 document_id uuid PRIMARY KEY REFERENCES documents(id), state varchar(20) NOT NULL DEFAULT 'QUEUED',
 attempts integer NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT now(),
 last_error varchar(500), updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO processing_jobs(document_id)
 SELECT id FROM documents WHERE status IN ('UPLOADED','QUEUED','PREPROCESSING','VALIDATING') AND original_path IS NOT NULL ON CONFLICT (document_id) DO NOTHING;
CREATE TABLE IF NOT EXISTS review_versions (
 id uuid PRIMARY KEY, document_id uuid NOT NULL REFERENCES documents(id), version bigint NOT NULL,
 decision varchar(30) NOT NULL, actor varchar(250) NOT NULL, reason varchar(2000),
 machine_json text NOT NULL, reviewed_json text NOT NULL, sha256 varchar(64) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(), UNIQUE(document_id,version)
);
CREATE TABLE IF NOT EXISTS audit_events (
 id bigserial PRIMARY KEY, actor varchar(250) NOT NULL, action varchar(100) NOT NULL,
 resource_id varchar(100) NOT NULL, details text NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS physical_movements (
 id uuid PRIMARY KEY, claim_id varchar(100) NOT NULL REFERENCES claim_cases(id),
 from_location varchar(500), to_location varchar(500) NOT NULL, custodian varchar(150) NOT NULL,
 actor varchar(250) NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS exchange_records (
 id uuid PRIMARY KEY, document_id uuid NOT NULL REFERENCES documents(id), review_version bigint NOT NULL,
 format varchar(20) NOT NULL, partner varchar(250) NOT NULL, actor varchar(250) NOT NULL,
 payload_sha256 varchar(64) NOT NULL, state varchar(30) NOT NULL DEFAULT 'EXPORTED',
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_documents_claim ON documents(claim_id,created_at);
CREATE INDEX IF NOT EXISTS ix_documents_status ON documents(status,created_at DESC) WHERE archived=false;
CREATE INDEX IF NOT EXISTS ix_document_fields_document ON document_fields(document_id);
CREATE INDEX IF NOT EXISTS ix_jobs_due ON processing_jobs(next_attempt_at) WHERE state IN ('QUEUED','RUNNING');
CREATE INDEX IF NOT EXISTS ix_audit_resource ON audit_events(resource_id,id DESC);
CREATE INDEX IF NOT EXISTS ix_review_document ON review_versions(document_id,version DESC);

@@
CREATE TABLE IF NOT EXISTS SPRING_SESSION (
 PRIMARY_ID CHAR(36) NOT NULL, SESSION_ID CHAR(36) NOT NULL, CREATION_TIME BIGINT NOT NULL,
 LAST_ACCESS_TIME BIGINT NOT NULL, MAX_INACTIVE_INTERVAL INT NOT NULL,
 EXPIRY_TIME BIGINT NOT NULL, PRINCIPAL_NAME VARCHAR(100),
 CONSTRAINT SPRING_SESSION_PK PRIMARY KEY (PRIMARY_ID)
);
CREATE UNIQUE INDEX IF NOT EXISTS SPRING_SESSION_IX1 ON SPRING_SESSION (SESSION_ID);
CREATE INDEX IF NOT EXISTS SPRING_SESSION_IX2 ON SPRING_SESSION (EXPIRY_TIME);
CREATE INDEX IF NOT EXISTS SPRING_SESSION_IX3 ON SPRING_SESSION (PRINCIPAL_NAME);
CREATE TABLE IF NOT EXISTS SPRING_SESSION_ATTRIBUTES (
 SESSION_PRIMARY_ID CHAR(36) NOT NULL, ATTRIBUTE_NAME VARCHAR(200) NOT NULL, ATTRIBUTE_BYTES BYTEA NOT NULL,
 CONSTRAINT SPRING_SESSION_ATTRIBUTES_PK PRIMARY KEY (SESSION_PRIMARY_ID, ATTRIBUTE_NAME),
 CONSTRAINT SPRING_SESSION_ATTRIBUTES_FK FOREIGN KEY (SESSION_PRIMARY_ID) REFERENCES SPRING_SESSION(PRIMARY_ID) ON DELETE CASCADE
);

@@
CREATE TABLE IF NOT EXISTS capture_uploads (
 document_id uuid NOT NULL REFERENCES documents(id), request_key varchar(100) NOT NULL,
 sha256 varchar(64) NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(document_id,request_key)
);
CREATE OR REPLACE FUNCTION reject_history_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'History records are append-only'; END;
$$;
CREATE OR REPLACE TRIGGER audit_append_only BEFORE UPDATE OR DELETE ON audit_events FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE OR REPLACE TRIGGER reviews_append_only BEFORE UPDATE OR DELETE ON review_versions FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE OR REPLACE TRIGGER custody_append_only BEFORE UPDATE OR DELETE ON physical_movements FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE OR REPLACE TRIGGER exchange_append_only BEFORE UPDATE OR DELETE ON exchange_records FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

@@
CREATE TABLE IF NOT EXISTS share_grants (
 id uuid PRIMARY KEY, document_id uuid NOT NULL REFERENCES documents(id), review_version bigint NOT NULL,
 token_sha256 varchar(64) NOT NULL UNIQUE, expires_at timestamptz NOT NULL,
 revoked boolean NOT NULL DEFAULT false, created_by varchar(250) NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_share_document ON share_grants(document_id,created_at DESC);

@@

ALTER TABLE documents ADD COLUMN IF NOT EXISTS document_name varchar(255);
@@

CREATE TABLE IF NOT EXISTS scanner_uploads (
    capture_id UUID PRIMARY KEY,
    document_id UUID NOT NULL REFERENCES documents(id),
    sha256 VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);

@@
CREATE TABLE IF NOT EXISTS app_users (
 id uuid PRIMARY KEY, email varchar(254) NOT NULL UNIQUE, password_hash varchar(100) NOT NULL,
 roles varchar(300) NOT NULL, enabled boolean NOT NULL DEFAULT true, created_at timestamptz NOT NULL DEFAULT now()
);

@@
ALTER TABLE app_users ADD COLUMN IF NOT EXISTS token_version integer NOT NULL DEFAULT 0;
ALTER TABLE documents ADD COLUMN IF NOT EXISTS approver_user_id uuid REFERENCES app_users(id);
ALTER TABLE documents ADD COLUMN IF NOT EXISTS approval_submitted_by varchar(254);

@@
CREATE TABLE IF NOT EXISTS document_folders (
 id uuid PRIMARY KEY, name varchar(120) NOT NULL, created_by varchar(254) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_document_folders_name ON document_folders(lower(name));
CREATE TABLE IF NOT EXISTS document_folder_documents (
 folder_id uuid NOT NULL REFERENCES document_folders(id) ON DELETE CASCADE,
 document_id uuid NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
 added_by varchar(254) NOT NULL, added_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(folder_id,document_id)
);
CREATE INDEX IF NOT EXISTS ix_folder_documents_document ON document_folder_documents(document_id);

@@
CREATE TABLE IF NOT EXISTS categories (
 id uuid PRIMARY KEY, name varchar(150) NOT NULL, description varchar(2000) NOT NULL DEFAULT '',
 is_active boolean NOT NULL DEFAULT true, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
@@
CREATE UNIQUE INDEX IF NOT EXISTS categories_name_unique ON categories (lower(name));

@@
CREATE TABLE IF NOT EXISTS document_page_categories (
 document_id uuid NOT NULL REFERENCES documents(id), page integer NOT NULL CHECK (page > 0),
 category_id uuid NOT NULL, category_name varchar(150) NOT NULL,
 PRIMARY KEY(document_id, page)
);

@@
CREATE TABLE IF NOT EXISTS document_types (
 id uuid PRIMARY KEY, name varchar(100) NOT NULL, description varchar(2000) NOT NULL DEFAULT '',
 is_active boolean NOT NULL DEFAULT true, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
@@
CREATE UNIQUE INDEX IF NOT EXISTS document_types_name_unique ON document_types (lower(name));

ALTER TABLE documents ADD COLUMN IF NOT EXISTS supporting_document_id UUID REFERENCES documents(id);

CREATE TABLE IF NOT EXISTS app_roles (
 id uuid PRIMARY KEY, code varchar(64) NOT NULL UNIQUE, name varchar(100) NOT NULL,
 description varchar(2000) NOT NULL DEFAULT '', is_active boolean NOT NULL DEFAULT true,
 built_in boolean NOT NULL DEFAULT false, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO app_roles(id,code,name,built_in) VALUES
 ('00000000-0000-0000-0000-000000000001','ROLE_ADMIN','Administrator',true),
 ('00000000-0000-0000-0000-000000000002','ROLE_OPERATOR','Operator',true),
 ('00000000-0000-0000-0000-000000000003','ROLE_REVIEWER','Reviewer',true),
 ('00000000-0000-0000-0000-000000000004','ROLE_SUPERVISOR','Supervisor',true),
 ('00000000-0000-0000-0000-000000000005','ROLE_APPROVER','Approver',true)
 ON CONFLICT DO NOTHING;

@@
CREATE TABLE IF NOT EXISTS document_custody (
 document_id uuid PRIMARY KEY REFERENCES documents(id), holder varchar(150), location varchar(500),
 reference varchar(100) NOT NULL DEFAULT '', version bigint NOT NULL DEFAULT 0,
 updated_at timestamptz NOT NULL DEFAULT now()
);
@@
CREATE TABLE IF NOT EXISTS document_custody_transfers (
 id uuid PRIMARY KEY, document_id uuid NOT NULL REFERENCES documents(id), version bigint NOT NULL,
 from_holder varchar(150), to_holder varchar(150) NOT NULL,
 from_location varchar(500), to_location varchar(500) NOT NULL,
 from_reference varchar(100), to_reference varchar(100) NOT NULL,
 note varchar(2000) NOT NULL, actor varchar(250) NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(document_id,version)
);
@@
ALTER TABLE documents ADD COLUMN IF NOT EXISTS forwarded_for_review boolean NOT NULL DEFAULT false;
@@
UPDATE documents d SET forwarded_for_review=true
WHERE d.forwarded_for_review=false AND (d.review_state='FORWARDED_FOR_REVIEW' OR EXISTS (
    SELECT 1 FROM document_custody_transfers t
    WHERE t.document_id=d.id AND t.note='Document forwarded for review'
));
@@
CREATE TABLE IF NOT EXISTS document_approval_page_feedback (
    document_id uuid NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    page integer NOT NULL CHECK (page > 0),
    comment varchar(2000) NOT NULL,
    actor varchar(254) NOT NULL,
    updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(document_id,page)
);
@@
CREATE OR REPLACE TRIGGER document_custody_append_only BEFORE UPDATE OR DELETE ON document_custody_transfers FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();

@@
ALTER TABLE documents ADD COLUMN IF NOT EXISTS captured_by varchar(254);
@@
ALTER TABLE document_custody ALTER COLUMN holder TYPE varchar(254);
@@
ALTER TABLE document_custody_transfers ALTER COLUMN from_holder TYPE varchar(254);
@@
ALTER TABLE document_custody_transfers ALTER COLUMN to_holder TYPE varchar(254);
@@
UPDATE documents d SET captured_by=(
 SELECT a.actor FROM audit_events a WHERE a.resource_id=CAST(d.id AS VARCHAR)
 AND a.action IN ('CAPTURE_PAGES_ADDED','PROCESSING_QUEUED')
 AND a.actor NOT IN ('processing-worker','local-workspace','anonymousUser','scanner-agent','scanner')
 ORDER BY a.id LIMIT 1
) WHERE d.captured_by IS NULL;

@@
CREATE TABLE IF NOT EXISTS app_permissions (
 code varchar(80) PRIMARY KEY, name varchar(100) NOT NULL, module varchar(60) NOT NULL, description varchar(2000) NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS role_permissions (
 role_id uuid NOT NULL REFERENCES app_roles(id) ON DELETE CASCADE,
 permission_code varchar(80) NOT NULL REFERENCES app_permissions(code), PRIMARY KEY(role_id,permission_code)
);
ALTER TABLE app_roles ADD COLUMN IF NOT EXISTS permissions_initialized boolean NOT NULL DEFAULT false;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.view','View claims','Claims','Browse documents, extracted content, and page images.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.capture','Manage manual uploads','Manual','Upload new documents and merge supporting pages.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.edit','Edit claims','Claims','Edit extracted document text, fields, and page categories in claim details.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.review','Review claims','Claims','Verify pages and approve or reject claim reviews.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.retry','Retry recognition','Claims','Restart recognition for failed documents.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.archive','Archive claims','Claims','Archive individual documents or a selection.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.download','Download claims','Claims','Download original files, searchable PDFs, and text.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.audit','View claims audit history','Claims','Inspect audit history and earlier review versions.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.share','Manage sharing','Claims','Create and revoke document share links.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.exchange','Manage exchanges','Claims','Record document exchanges.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('documents.lifecycle','Manage document lifecycle','Claims','Restore or reopen documents and manage retention and legal holds.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('records.view','View records','Records','View physical records and transfer history.') ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description) VALUES ('records.transfer','Manage record transfers','Records','Assign holders and record physical transfers.') ON CONFLICT(code) DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.view' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.capture' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.edit' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.review' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.retry' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.archive' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.download' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.audit' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.share' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.exchange' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.lifecycle' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'records.view' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'records.transfer' FROM app_roles WHERE code='ROLE_ADMIN' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.view' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.capture' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.edit' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.review' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.retry' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.download' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.audit' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.share' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.exchange' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.lifecycle' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'records.view' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'records.transfer' FROM app_roles WHERE code='ROLE_SUPERVISOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.view' FROM app_roles WHERE code='ROLE_OPERATOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.capture' FROM app_roles WHERE code='ROLE_OPERATOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.download' FROM app_roles WHERE code='ROLE_OPERATOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'records.view' FROM app_roles WHERE code='ROLE_OPERATOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.edit' FROM app_roles WHERE code='ROLE_OPERATOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.retry' FROM app_roles WHERE code='ROLE_OPERATOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'records.transfer' FROM app_roles WHERE code='ROLE_OPERATOR' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.view' FROM app_roles WHERE code='ROLE_REVIEWER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.capture' FROM app_roles WHERE code='ROLE_REVIEWER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.download' FROM app_roles WHERE code='ROLE_REVIEWER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.audit' FROM app_roles WHERE code='ROLE_REVIEWER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'records.view' FROM app_roles WHERE code='ROLE_REVIEWER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.review' FROM app_roles WHERE code='ROLE_REVIEWER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.retry' FROM app_roles WHERE code='ROLE_REVIEWER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.view' FROM app_roles WHERE code='ROLE_APPROVER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.download' FROM app_roles WHERE code='ROLE_APPROVER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
INSERT INTO role_permissions(role_id,permission_code) SELECT id,'documents.review' FROM app_roles WHERE code='ROLE_APPROVER' AND permissions_initialized=false ON CONFLICT DO NOTHING;
UPDATE app_roles SET permissions_initialized=true WHERE code IN ('ROLE_ADMIN','ROLE_SUPERVISOR','ROLE_OPERATOR','ROLE_REVIEWER','ROLE_APPROVER');
INSERT INTO role_permissions(role_id,permission_code)
 SELECT approver.id,rp.permission_code FROM app_roles auditor
 JOIN role_permissions rp ON rp.role_id=auditor.id
 JOIN app_roles approver ON approver.code='ROLE_APPROVER'
 WHERE auditor.code='ROLE_AUDITOR' ON CONFLICT DO NOTHING;
UPDATE app_users SET roles=replace(roles,'ROLE_AUDITOR','ROLE_APPROVER'),token_version=token_version+1 WHERE position('ROLE_AUDITOR' in roles)>0;
DELETE FROM role_permissions WHERE role_id IN (SELECT id FROM app_roles WHERE code='ROLE_AUDITOR');
DELETE FROM app_roles WHERE code='ROLE_AUDITOR';
UPDATE app_users SET email='approver@gmail.com' WHERE email='auditor@gmail.com'
 AND NOT EXISTS (SELECT 1 FROM app_users WHERE email='approver@gmail.com');
ALTER TABLE app_roles ADD COLUMN IF NOT EXISTS permission_version bigint NOT NULL DEFAULT 0;

@@
ALTER TABLE app_permissions ADD COLUMN IF NOT EXISTS admin_only boolean NOT NULL DEFAULT false;
INSERT INTO app_permissions(code,name,module,description,admin_only) VALUES
 ('users.view','View users','Users','Browse, search, filter, and view user accounts.',true),
 ('users.create','Create users','Users','Create accounts and assign their initial roles.',true),
 ('users.edit','Edit users','Users','Change email, password, roles, and enabled status.',true),
 ('users.delete','Delete users','Users','Permanently delete accounts while preserving the last enabled administrator.',true)
 ON CONFLICT(code) DO NOTHING;

@@
ALTER TABLE app_permissions ADD COLUMN IF NOT EXISTS system_defined boolean NOT NULL DEFAULT false;
UPDATE app_permissions SET system_defined=true WHERE code IN (
 'documents.view','View claims','documents.edit','Edit claims','documents.retry',
 'documents.archive','Archive claims','documents.audit','View claims audit history','documents.exchange','documents.lifecycle',
 'records.view','View records','users.view','View users','users.edit','Edit users'
);

@@
CREATE TABLE IF NOT EXISTS app_modules (
 id uuid PRIMARY KEY, code varchar(60) NOT NULL UNIQUE, name varchar(60) NOT NULL,
 description varchar(2000) NOT NULL DEFAULT '', is_active boolean NOT NULL DEFAULT true,
 system_defined boolean NOT NULL DEFAULT false, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS app_modules_name_unique ON app_modules(lower(name));
INSERT INTO app_modules(id,code,name,description,system_defined) VALUES
 ('10000000-0000-0000-0000-000000000001','claims','Claims','Claim documents, recognition, and review.',true),
 ('10000000-0000-0000-0000-000000000002','records','Records','Physical records and custody transfers.',true),
 ('10000000-0000-0000-0000-000000000003','manual','Manual','Manual document uploads and supporting pages.',true),
 ('10000000-0000-0000-0000-000000000004','users','Users','User account management.',true),
 ('10000000-0000-0000-0000-000000000005','categories','Categories','Document category management.',true),
 ('10000000-0000-0000-0000-000000000006','document_types','Document Types','Document type management.',true),
 ('10000000-0000-0000-0000-000000000007','roles','Roles','Role definitions and access assignments.',true),
 ('10000000-0000-0000-0000-000000000008','permissions','Permissions','Permission definitions and role grants.',true)
 ON CONFLICT DO NOTHING;
INSERT INTO app_modules(id,code,name)
 SELECT CAST(md5('module:' || lower(p.module)) AS uuid),
        'custom_' || substr(md5(lower(p.module)),1,16),min(p.module)
 FROM app_permissions p WHERE NOT EXISTS (SELECT 1 FROM app_modules m WHERE lower(m.name)=lower(p.module))
 GROUP BY lower(p.module) ON CONFLICT DO NOTHING;
ALTER TABLE app_permissions ADD COLUMN IF NOT EXISTS module_id uuid REFERENCES app_modules(id);
UPDATE app_permissions p SET module_id=m.id FROM app_modules m WHERE p.module_id IS NULL AND lower(p.module)=lower(m.name);

@@
-- Requested default module permission catalog. Preserve existing definitions and role grants.
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.view','View claims',m.name,'View a claim document.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.view_all','View all claims',m.name,'View all claim documents.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.edit','Edit claims',m.name,'Edit extracted document text, fields, and page categories in claim details.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.archive','Archive claims',m.name,'Archive claim documents.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.rename','Rename claims',m.name,'Rename claim documents.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.download','Download claims',m.name,'Download claim documents.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.audit','View claims audit history',m.name,'View claim audit history.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.summary','View claims summary',m.name,'View claim summaries and extracted information.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.review','Review claims',m.name,'Verify pages and approve or reject claim reviews.',false,true,m.id FROM app_modules m WHERE m.code='claims' OR (lower(m.name)=lower('Claims') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='claims'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'records.view','View records',m.name,'View a physical document record.',false,true,m.id FROM app_modules m WHERE m.code='records' OR (lower(m.name)=lower('Records') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='records'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'records.view_all','View all records',m.name,'View all physical document records.',false,true,m.id FROM app_modules m WHERE m.code='records' OR (lower(m.name)=lower('Records') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='records'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'records.history','View record transfer history',m.name,'View transfer history for a record.',false,true,m.id FROM app_modules m WHERE m.code='records' OR (lower(m.name)=lower('Records') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='records'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'records.history_all','View all record transfer history',m.name,'View transfer history across all records.',false,true,m.id FROM app_modules m WHERE m.code='records' OR (lower(m.name)=lower('Records') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='records'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'records.transfer','Manage record transfers',m.name,'Assign holders and manage physical document transfers.',false,true,m.id FROM app_modules m WHERE m.code='records' OR (lower(m.name)=lower('Records') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='records'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'documents.capture','Manage manual uploads',m.name,'Upload new documents and merge supporting pages.',false,true,m.id FROM app_modules m WHERE m.code='manual' OR (lower(m.name)=lower('Manual') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='manual'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'users.create','Create users',m.name,'Create users.',true,true,m.id FROM app_modules m WHERE m.code='users' OR (lower(m.name)=lower('Users') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='users'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'users.view','View users',m.name,'View an individual user.',true,true,m.id FROM app_modules m WHERE m.code='users' OR (lower(m.name)=lower('Users') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='users'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'users.view_all','View all users',m.name,'Browse and search all users.',true,true,m.id FROM app_modules m WHERE m.code='users' OR (lower(m.name)=lower('Users') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='users'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'users.edit','Edit users',m.name,'Edit users.',true,true,m.id FROM app_modules m WHERE m.code='users' OR (lower(m.name)=lower('Users') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='users'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'users.delete','Delete users',m.name,'Delete users.',true,true,m.id FROM app_modules m WHERE m.code='users' OR (lower(m.name)=lower('Users') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='users'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'categories.create','Create categories',m.name,'Create categories.',true,true,m.id FROM app_modules m WHERE m.code='categories' OR (lower(m.name)=lower('Categories') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='categories'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'categories.view','View categories',m.name,'View an individual category.',true,true,m.id FROM app_modules m WHERE m.code='categories' OR (lower(m.name)=lower('Categories') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='categories'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'categories.view_all','View all categories',m.name,'Browse and search all categories.',true,true,m.id FROM app_modules m WHERE m.code='categories' OR (lower(m.name)=lower('Categories') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='categories'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'categories.edit','Edit categories',m.name,'Edit categories.',true,true,m.id FROM app_modules m WHERE m.code='categories' OR (lower(m.name)=lower('Categories') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='categories'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'categories.delete','Delete categories',m.name,'Delete categories.',true,true,m.id FROM app_modules m WHERE m.code='categories' OR (lower(m.name)=lower('Categories') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='categories'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'roles.create','Create roles',m.name,'Create roles.',true,true,m.id FROM app_modules m WHERE m.code='roles' OR (lower(m.name)=lower('Roles') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='roles'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'roles.view','View roles',m.name,'View an individual role.',true,true,m.id FROM app_modules m WHERE m.code='roles' OR (lower(m.name)=lower('Roles') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='roles'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'roles.view_all','View all roles',m.name,'Browse and search all roles.',true,true,m.id FROM app_modules m WHERE m.code='roles' OR (lower(m.name)=lower('Roles') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='roles'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'roles.edit','Edit roles',m.name,'Edit roles.',true,true,m.id FROM app_modules m WHERE m.code='roles' OR (lower(m.name)=lower('Roles') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='roles'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'roles.delete','Delete roles',m.name,'Delete roles.',true,true,m.id FROM app_modules m WHERE m.code='roles' OR (lower(m.name)=lower('Roles') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='roles'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'permissions.create','Create permissions',m.name,'Create permissions.',true,true,m.id FROM app_modules m WHERE m.code='permissions' OR (lower(m.name)=lower('Permissions') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='permissions'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'permissions.view','View permissions',m.name,'View an individual permission.',true,true,m.id FROM app_modules m WHERE m.code='permissions' OR (lower(m.name)=lower('Permissions') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='permissions'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'permissions.view_all','View all permissions',m.name,'Browse and search all permissions.',true,true,m.id FROM app_modules m WHERE m.code='permissions' OR (lower(m.name)=lower('Permissions') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='permissions'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'permissions.edit','Edit permissions',m.name,'Edit permissions.',true,true,m.id FROM app_modules m WHERE m.code='permissions' OR (lower(m.name)=lower('Permissions') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='permissions'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'permissions.delete','Delete permissions',m.name,'Delete permissions.',true,true,m.id FROM app_modules m WHERE m.code='permissions' OR (lower(m.name)=lower('Permissions') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='permissions'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'document_types.create','Create document types',m.name,'Create document types.',true,true,m.id FROM app_modules m WHERE m.code='document_types' OR (lower(m.name)=lower('Document Types') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='document_types'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'document_types.view','View document types',m.name,'View an individual document type.',true,true,m.id FROM app_modules m WHERE m.code='document_types' OR (lower(m.name)=lower('Document Types') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='document_types'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'document_types.view_all','View all document types',m.name,'Browse and search all document types.',true,true,m.id FROM app_modules m WHERE m.code='document_types' OR (lower(m.name)=lower('Document Types') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='document_types'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'document_types.edit','Edit document types',m.name,'Edit document types.',true,true,m.id FROM app_modules m WHERE m.code='document_types' OR (lower(m.name)=lower('Document Types') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='document_types'))
 ON CONFLICT(code) DO NOTHING;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT 'document_types.delete','Delete document types',m.name,'Delete document types.',true,true,m.id FROM app_modules m WHERE m.code='document_types' OR (lower(m.name)=lower('Document Types') AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='document_types'))
 ON CONFLICT(code) DO NOTHING;
UPDATE app_permissions p SET module_id=m.id FROM app_modules m WHERE p.module_id IS NULL AND lower(p.module)=lower(m.name);

@@
-- All access is granted through role permissions, without role-name restrictions.
UPDATE app_permissions SET admin_only=false;
INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined,module_id)
 SELECT seed.code,seed.name,m.name,seed.description,false,true,m.id
 FROM (VALUES
 ('modules.create','Create modules','Create application modules.'),
 ('modules.view','View modules','View an individual module.'),
 ('modules.view_all','View all modules','Browse all modules.'),
 ('modules.edit','Edit modules','Edit module definitions.'),
 ('modules.delete','Delete modules','Delete unused custom modules.'),
 ('permissions.assign','Manage access control','Assign module permissions to any role in IAM.')
 ) AS seed(code,name,description) JOIN app_modules m ON m.code='permissions' OR (lower(m.name)='permissions' AND NOT EXISTS (SELECT 1 FROM app_modules WHERE code='permissions'))
 ON CONFLICT(code) DO NOTHING;
ALTER TABLE app_roles ADD COLUMN IF NOT EXISTS unrestricted_access_initialized boolean NOT NULL DEFAULT false;
INSERT INTO role_permissions(role_id,permission_code)
 SELECT r.id,p.code FROM app_roles r CROSS JOIN app_permissions p
 WHERE r.code='ROLE_ADMIN' AND r.unrestricted_access_initialized=false
 ON CONFLICT DO NOTHING;
UPDATE app_roles SET unrestricted_access_initialized=true WHERE code='ROLE_ADMIN';

@@
-- Normalize the default permission labels and keep the Claims catalog to nine actions.
UPDATE app_permissions p SET name=labels.name FROM (VALUES
 ('documents.view','View claims'),
 ('documents.view_all','View all claims'),
 ('documents.edit','Edit claims'),
 ('users.view','View users'),
 ('users.view_all','View all users'),
 ('users.create','Create users'),
 ('users.edit','Edit users'),
 ('users.delete','Delete users'),
 ('categories.view','View categories'),
 ('categories.view_all','View all categories'),
 ('categories.create','Create categories'),
 ('categories.edit','Edit categories'),
 ('categories.delete','Delete categories'),
 ('roles.view','View roles'),
 ('roles.view_all','View all roles'),
 ('roles.create','Create roles'),
 ('roles.edit','Edit roles'),
 ('roles.delete','Delete roles'),
 ('permissions.view','View permissions'),
 ('permissions.view_all','View all permissions'),
 ('permissions.create','Create permissions'),
 ('permissions.edit','Edit permissions'),
 ('permissions.delete','Delete permissions'),
 ('document_types.view','View document types'),
 ('document_types.view_all','View all document types'),
 ('document_types.create','Create document types'),
 ('document_types.edit','Edit document types'),
 ('document_types.delete','Delete document types'),
 ('modules.view','View modules'),
 ('modules.view_all','View all modules'),
 ('modules.create','Create modules'),
 ('modules.edit','Edit modules'),
 ('modules.delete','Delete modules'),
 ('documents.archive','Archive claims'),
 ('documents.rename','Rename claims'),
 ('documents.download','Download claims'),
 ('documents.audit','View claims audit history'),
 ('documents.summary','View claims summary'),
 ('documents.review','Review claims'),
 ('documents.capture','Manage manual uploads'),
 ('records.view','View records'),
 ('records.view_all','View all records'),
 ('records.history','View record transfer history'),
 ('records.history_all','View all record transfer history'),
 ('records.transfer','Manage record transfers'),
 ('permissions.assign','Manage access control')
) AS labels(code,name) WHERE p.code=labels.code;
UPDATE app_permissions p SET module_id=m.id,module=m.name FROM app_modules m WHERE p.code='documents.capture' AND m.code='manual';
UPDATE app_roles SET permission_version=permission_version+1 WHERE id IN (SELECT role_id FROM role_permissions WHERE permission_code IN (SELECT p.code FROM app_permissions p WHERE ((p.module_id IN (SELECT id FROM app_modules WHERE code='claims') OR lower(p.module)='claims') OR p.code IN ('documents.retry','documents.share','documents.exchange','documents.lifecycle')) AND p.code NOT IN ('documents.view','documents.view_all','documents.edit','documents.archive','documents.rename','documents.download','documents.audit','documents.summary','documents.review')));
DELETE FROM role_permissions WHERE permission_code IN (SELECT p.code FROM app_permissions p WHERE ((p.module_id IN (SELECT id FROM app_modules WHERE code='claims') OR lower(p.module)='claims') OR p.code IN ('documents.retry','documents.share','documents.exchange','documents.lifecycle')) AND p.code NOT IN ('documents.view','documents.view_all','documents.edit','documents.archive','documents.rename','documents.download','documents.audit','documents.summary','documents.review'));
DELETE FROM app_permissions p WHERE ((p.module_id IN (SELECT id FROM app_modules WHERE code='claims') OR lower(p.module)='claims') OR p.code IN ('documents.retry','documents.share','documents.exchange','documents.lifecycle')) AND p.code NOT IN ('documents.view','documents.view_all','documents.edit','documents.archive','documents.rename','documents.download','documents.audit','documents.summary','documents.review');

UPDATE app_permissions SET description='Edit extracted document text, fields, and page categories in claim details.' WHERE code='documents.edit';
UPDATE app_permissions SET description='Verify pages and approve or reject claim reviews.' WHERE code='documents.review';

@@
CREATE TABLE IF NOT EXISTS scan_settings (
 id integer PRIMARY KEY CHECK (id = 1),
 mode varchar(10) NOT NULL
);
ALTER TABLE scan_settings
 DROP CONSTRAINT IF EXISTS scan_settings_mode_check,
 ADD CONSTRAINT scan_settings_mode_check CHECK (mode IN ('AUTOMATIC', 'PROMPTED', 'BOTH', 'DISABLED'));
INSERT INTO scan_settings(id, mode) VALUES (1, 'AUTOMATIC') ON CONFLICT (id) DO NOTHING;
ALTER TABLE scanner_uploads ADD COLUMN IF NOT EXISTS prompted_folder_id uuid;
ALTER TABLE scanner_uploads ADD COLUMN IF NOT EXISTS merged_into_main boolean NOT NULL DEFAULT false;
ALTER TABLE scan_settings ADD COLUMN IF NOT EXISTS pairing_token text;
