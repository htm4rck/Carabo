-- The finance owner imports the receipt independently. An operator cannot create a policy or authorize money.
CREATE TABLE carabo.retention_contract (
    business_code varchar(50) NOT NULL REFERENCES carabo.tenant(business_code),
    version integer NOT NULL CHECK (version>0),
    agent_ruc varchar(11) NOT NULL CHECK (agent_ruc ~ '^[0-9]{11}$'),
    start_date date NOT NULL, end_date date NOT NULL CHECK (end_date>=start_date),
    owner_reference text NOT NULL CHECK (length(trim(owner_reference))>0),
    signer_sha256 text NOT NULL CHECK (signer_sha256 ~ '^[a-f0-9]{64}$'),
    enabled boolean NOT NULL DEFAULT false,
    PRIMARY KEY(business_code,version)
);
CREATE TABLE carabo.retention_payment (
    business_code varchar(50) NOT NULL, version integer NOT NULL,
    document_id UUID NOT NULL REFERENCES carabo.document(id),
    payment_ref varchar(150) NOT NULL CHECK(length(trim(payment_ref))>0),
    payment_date date NOT NULL, gross numeric(18,2) NOT NULL CHECK(gross>0),
    retained numeric(18,2) NOT NULL CHECK(retained>0 AND retained<gross),
    confirmation_ref varchar(150) NOT NULL CHECK(length(trim(confirmation_ref))>0),
    xml_sha256 text NOT NULL CHECK(xml_sha256 ~ '^[a-f0-9]{64}$'),
    PRIMARY KEY(business_code,payment_ref),
    UNIQUE(business_code,confirmation_ref), UNIQUE(business_code,xml_sha256),
    FOREIGN KEY(business_code,version) REFERENCES carabo.retention_contract(business_code,version)
);
CREATE TABLE carabo.retention_receipt (
    business_code varchar(50) NOT NULL, payment_ref varchar(150) NOT NULL,
    document_id UUID NOT NULL REFERENCES carabo.document(id),
    agent_ruc varchar(11) NOT NULL, certificate_number varchar(30) NOT NULL,
    posted_by varchar(100) NOT NULL, posted_at timestamptz NOT NULL DEFAULT now(),
    evidence jsonb NOT NULL,
    PRIMARY KEY(business_code,payment_ref), UNIQUE(business_code,agent_ruc,certificate_number),
    FOREIGN KEY(business_code,payment_ref) REFERENCES carabo.retention_payment(business_code,payment_ref)
);
CREATE INDEX retention_document ON carabo.retention_receipt (business_code,document_id);
CREATE FUNCTION carabo.protect_retention_evidence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'Retention evidence is immutable';
END $$;
CREATE TRIGGER immutable_retention BEFORE UPDATE OR DELETE ON carabo.retention_receipt
FOR EACH ROW EXECUTE FUNCTION carabo.protect_retention_evidence();
CREATE TRIGGER immutable_retention_payment BEFORE UPDATE OR DELETE ON carabo.retention_payment
FOR EACH ROW EXECUTE FUNCTION carabo.protect_retention_evidence();
