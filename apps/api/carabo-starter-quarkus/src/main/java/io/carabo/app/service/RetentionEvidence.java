package io.carabo.app.service;

import io.carabo.signer.XmlSignatureVerifier;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import javax.xml.XMLConstants;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

/** One signed PEN CRE for one independently confirmed payment in the contracted BETA profile. */
final class RetentionEvidence {
    static final String BASIC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";
    static final String AGG = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
    static final String SUN = "urn:sunat:names:specification:ubl:peru:schema:xsd:SunatAggregateComponents-1";
    static final String CRE = "urn:sunat:names:specification:ubl:peru:schema:xsd:Retention-1";

    static String verify(String xml, String fingerprint, String agent, String seller, String number,
                         LocalDate issued, LocalDate paid, BigDecimal total, BigDecimal gross, BigDecimal retained) {
        try {
            var dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var root = dbf.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement();
            check(CRE.equals(root.getNamespaceURI()) && "Retention".equals(root.getLocalName()));
            var refs = root.getElementsByTagNameNS(XMLSignature.XMLNS,"Reference");
            check(refs.getLength()==1 && ((Element)refs.item(0)).hasAttribute("URI") &&
                ((Element)refs.item(0)).getAttribute("URI").isEmpty());
            var transforms = root.getElementsByTagNameNS(XMLSignature.XMLNS,"Transform");
            check(transforms.getLength()==1 && (XMLSignature.XMLNS+"enveloped-signature")
                .equals(((Element)transforms.item(0)).getAttribute("Algorithm")));
            var signed = XmlSignatureVerifier.verify(xml);
            check(signed.valid() && fingerprint.equals(ExternalFiscalArtifacts.sha256(signed.certificate().getEncoded())));
            check(agent.equals(party(root,"AgentParty")) && seller.equals(party(root,"ReceiverParty")));
            var certificate = child(root,BASIC,"ID").getTextContent();
            check(certificate.matches("R[A-Z0-9]{3}-[0-9]{1,8}") && paid.toString().equals(child(root,BASIC,"IssueDate").getTextContent()));
            check("01".equals(child(root,SUN,"SUNATRetentionSystemCode").getTextContent()));
            check(new BigDecimal(child(root,SUN,"SUNATRetentionPercent").getTextContent()).compareTo(new BigDecimal("3"))==0);
            amount(root,BASIC,"TotalInvoiceAmount",retained);
            amount(root,SUN,"SUNATTotalPaid",gross.subtract(retained));
            var ref = child(root,SUN,"SUNATRetentionDocumentReference");
            var id = child(ref,BASIC,"ID");
            check("01".equals(id.getAttribute("schemeID")) && number.equals(id.getTextContent()));
            check(issued.toString().equals(child(ref,BASIC,"IssueDate").getTextContent()));
            amount(ref,BASIC,"TotalInvoiceAmount",total);
            var payment = child(ref,AGG,"Payment");
            check(paid.toString().equals(child(payment,BASIC,"PaidDate").getTextContent()));
            amount(payment,BASIC,"PaidAmount",gross);
            var info = child(ref,SUN,"SUNATRetentionInformation");
            check(paid.toString().equals(child(info,SUN,"SUNATRetentionDate").getTextContent()));
            amount(info,SUN,"SUNATRetentionAmount",retained);
            amount(info,SUN,"SUNATNetTotalPaid",gross.subtract(retained));
            return certificate;
        } catch(Exception invalid) {
            throw new jakarta.ws.rs.BadRequestException("El CRE firmado no concilia con el pago confirmado");
        }
    }

    private static String party(Element root,String role) {
        var id=child(child(child(root,AGG,role),AGG,"PartyIdentification"),BASIC,"ID");
        check("6".equals(id.getAttribute("schemeID")));
        return id.getTextContent();
    }
    private static void amount(Element parent,String namespace,String field,BigDecimal expected) {
        var e=child(parent,namespace,field);
        check("PEN".equals(e.getAttribute("currencyID")) && e.getTextContent().matches("[0-9]{1,16}([.][0-9]{1,2})?")
            && new BigDecimal(e.getTextContent()).compareTo(expected)==0);
    }
    private static Element child(Element parent,String ns,String name) {
        Element result=null;
        for(var current=parent.getFirstChild(); current!=null; current=current.getNextSibling()) {
            if(current instanceof Element e && name.equals(e.getLocalName()) && ns.equals(e.getNamespaceURI())) {
                check(result==null);
                result=e;
            }
        }
        check(result!=null);
        return result;
    }
    private static void check(boolean accepted) {
        if(!accepted) throw new IllegalArgumentException();
    }
}
