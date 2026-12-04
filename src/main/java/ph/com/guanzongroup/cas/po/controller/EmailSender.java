package ph.com.guanzongroup.cas.po.controller;

import static ph.com.guanzongroup.cas.po.utility.Results.error;
import static ph.com.guanzongroup.cas.po.utility.Results.isSuccess;
import static ph.com.guanzongroup.cas.po.utility.Results.success;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.mail.Authenticator;
import javax.mail.Message;
import javax.mail.MessagingException;
import javax.mail.PasswordAuthentication;
import javax.mail.Session;
import javax.mail.Transport;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeBodyPart;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import org.guanzon.appdriver.base.GRiderCAS;
import org.guanzon.appdriver.base.GuanzonException;
import org.guanzon.appdriver.base.MiscUtil;
import org.guanzon.appdriver.base.SQLUtil;
import org.guanzon.cas.inv.InvTransCons;
import org.json.simple.JSONObject;
import ph.com.guanzongroup.cas.po.model.Model_PO_Master;
import ph.com.guanzongroup.cas.po.model.Model_Send_Mail_Master;
import ph.com.guanzongroup.cas.po.services.PurchaseOrderModels;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStaticData;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStatus;

/**
 * Sends queued Send_Mail_Master records through SMTP, then tags them as sent.
 *
 * <p>
 * Call it only after the transaction that inserted the record is committed: an
 * email cannot be taken back by a rollback. When sending fails the record stays
 * pending, so it can be sent again.</p>
 *
 * <p>
 * SMTP settings are read from {config path}/config/mail.properties:</p>
 * <pre>
 * mail.smtp.host=smtp.example.com
 * mail.smtp.port=587
 * mail.smtp.auth=true
 * mail.smtp.starttls.enable=true
 * mail.smtp.starttls.required=true
 * mail.user=sender@example.com
 * mail.password=the app password, in plain text
 * </pre>
 */
public class EmailSender {

    private static final Logger LOG = Logger.getLogger(EmailSender.class.getName());

    /** cStatusxx of a successfully sent email. */
    private static final String MAIL_SENT = "2";

    /** Milliseconds before an unreachable mail server is given up on. */
    private static final String TIMEOUT = "20000";

    private final GRiderCAS poGRider;

    public EmailSender(GRiderCAS foGRider) {
        poGRider = foGRider;
    }

    /**
     * @param foMail a SendMailMaster used to open and update the record
     * @param fsMailNo Send_Mail_Master.sTransNox
     * @param fsAttachmentFolder folder holding the file named in sAttached
     */
    public JSONObject send(SendMailMaster foMail, String fsMailNo, String fsAttachmentFolder) {
        try {
            //its own DB transaction: the caller's is already committed
            foMail.setWithParentClass(false);
            JSONObject loJSON = foMail.openRecord(fsMailNo);
            if (!isSuccess(loJSON)) {
                return loJSON;
            }
            Model_Send_Mail_Master loModel = foMail.getModel();
            if (!PurchaseOrderStaticData.MAIL_PENDING.equals(loModel.getTransactionStatus())) {
                return error("The email was already processed.");
            }

            loJSON = checkStillValid(loModel);
            if (!isSuccess(loJSON)) {
                return loJSON;
            }

            Transport.send(buildMessage(loModel, fsAttachmentFolder));

            return markSent(foMail);
        } catch (Exception ex) {
            LOG.log(Level.SEVERE, "Unable to send email " + fsMailNo, ex);
            return error("Unable to send the email: " + ex.getMessage());
        }
    }

    /**
     * Sends every unsent (pending) Send_Mail_Master record, oldest first. One
     * failure does not stop the others; failed records stay pending.
     *
     * @param foFactory gives a new SendMailMaster for each record
     * @param fsAttachmentFolder folder holding the files named in sAttached
     * @return "success" when nothing failed; the message has the counts and
     * the reason of each failure
     */
    public JSONObject sendAllPending(Callable<SendMailMaster> foFactory, String fsAttachmentFolder) {
        List<String> laPending;
        try {
            laPending = pendingMailNos();
        } catch (SQLException ex) {
            LOG.log(Level.SEVERE, "Unable to read the unsent emails", ex);
            return error("Unable to read the unsent emails: " + ex.getMessage());
        }
        if (laPending.isEmpty()) {
            return success("There are no unsent emails.");
        }

        int lnSent = 0;
        StringBuilder loFailed = new StringBuilder();
        for (String lsMailNo : laPending) {
            JSONObject loJSON;
            try {
                loJSON = send(foFactory.call(), lsMailNo, fsAttachmentFolder);
            } catch (Exception ex) {
                LOG.log(Level.SEVERE, "Unable to send email " + lsMailNo, ex);
                loJSON = error(ex.getMessage());
            }
            if (isSuccess(loJSON)) {
                lnSent++;
            } else {
                loFailed.append("\n").append(lsMailNo).append(": ").append(loJSON.get("message"));
            }
        }

        String lsSummary = lnSent + " of " + laPending.size() + " unsent email(s) sent.";
        return loFailed.length() == 0 ? success(lsSummary) : error(lsSummary + loFailed);
    }

    private List<String> pendingMailNos() throws SQLException {
        ResultSet loRS = poGRider.executeQuery("SELECT sTransNox FROM Send_Mail_Master"
                + " WHERE cStatusxx = " + SQLUtil.toSQL(PurchaseOrderStaticData.MAIL_PENDING)
                + " ORDER BY dTransact, sTransNox");
        if (loRS == null) {
            throw new SQLException("Query execution failed.");
        }
        List<String> laList = new ArrayList<>();
        try {
            while (loRS.next()) {
                laList.add(loRS.getString("sTransNox"));
            }
        } finally {
            MiscUtil.close(loRS);
        }
        return laList;
    }

    /** A purchase order email is sent only while its PO is still Approved, Posted or Paid. */
    private JSONObject checkStillValid(Model_Send_Mail_Master foModel) throws SQLException, GuanzonException {
        if (!InvTransCons.PURCHASE_ORDER.equals(foModel.getSourceCode())) {
            return success();
        }
        Model_PO_Master loPO = new PurchaseOrderModels(poGRider).PurchaseOrderMaster();
        JSONObject loJSON = loPO.openRecord(foModel.getSourceNo());
        if (!isSuccess(loJSON)) {
            return loJSON;
        }
        String lsStatus = loPO.getTransactionStatus();
        if (PurchaseOrderStatus.APPROVED.equals(lsStatus)
                || PurchaseOrderStatus.POSTED.equals(lsStatus)
                || PurchaseOrderStaticData.STATUS_PAID.equals(lsStatus)) {
            return success();
        }
        return error("Not sent: purchase order " + foModel.getSourceNo() + " is no longer approved.");
    }

    private MimeMessage buildMessage(Model_Send_Mail_Master foModel, String fsAttachmentFolder)
            throws IOException, MessagingException {
        MimeMessage loMessage = new MimeMessage(createSession());
        loMessage.setFrom(new InternetAddress(foModel.getMailFrom()));
        addRecipients(loMessage, Message.RecipientType.TO, foModel.getMailTo());
        addRecipients(loMessage, Message.RecipientType.CC, foModel.getMailCC());
        addRecipients(loMessage, Message.RecipientType.BCC, foModel.getMailBCC());
        loMessage.setSubject(foModel.getSubject(), "UTF-8");

        MimeMultipart loContent = new MimeMultipart();
        MimeBodyPart loBody = new MimeBodyPart();
        loBody.setText(foModel.getMailBody() == null ? "" : foModel.getMailBody(), "UTF-8");
        loContent.addBodyPart(loBody);

        String lsAttachment = foModel.getAttachment();
        if (lsAttachment != null && !lsAttachment.trim().isEmpty()) {
            File loFile = new File(fsAttachmentFolder, lsAttachment.trim());
            if (!loFile.isFile()) {
                throw new IOException("Attachment not found: " + loFile.getPath());
            }
            MimeBodyPart loPart = new MimeBodyPart();
            loPart.attachFile(loFile);
            loContent.addBodyPart(loPart);
        }

        loMessage.setContent(loContent);
        return loMessage;
    }

    /** Addresses are saved separated by ";". */
    private static void addRecipients(MimeMessage foMessage, Message.RecipientType foType, String fsAddresses)
            throws MessagingException {
        if (fsAddresses == null) {
            return;
        }
        for (String lsAddress : fsAddresses.split(";")) {
            if (!lsAddress.trim().isEmpty()) {
                foMessage.addRecipient(foType, new InternetAddress(lsAddress.trim()));
            }
        }
    }

    /** SMTP settings; override to read them from somewhere else. */
    protected Properties loadSettings() throws IOException {
        File loFile = new File(System.getProperty("sys.default.path.config"), "/config/mail.properties");
        System.out.println("Loading SMTP settings from " + loFile.getPath());
        Properties loSettings = new Properties();
        try (InputStream loStream = new FileInputStream(loFile)) {
            loSettings.load(loStream);
        }
        return loSettings;
    }

    private Session createSession() throws IOException {
        final Properties loSettings = loadSettings();
        //without these a dead server would freeze the screen
        loSettings.putIfAbsent("mail.smtp.connectiontimeout", TIMEOUT);
        loSettings.putIfAbsent("mail.smtp.timeout", TIMEOUT);
        loSettings.putIfAbsent("mail.smtp.writetimeout", TIMEOUT);

        if (!Boolean.parseBoolean(loSettings.getProperty("mail.smtp.auth"))) {
            return Session.getInstance(loSettings);
        }
        final String lsPassword = loSettings.getProperty("mail.password", "").trim();
        if (lsPassword.isEmpty()) {
            throw new IOException("mail.password is empty in mail.properties.");
        }
        return Session.getInstance(loSettings, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(loSettings.getProperty("mail.user"), lsPassword);
            }
        });
    }

    /** The email is already gone here, so a failure to tag it is reported as such. */
    private JSONObject markSent(SendMailMaster foMail) {
        final String lsWarning = "The email was sent but its record was not updated";
        try {
            JSONObject loJSON = foMail.updateRecord();
            if (!isSuccess(loJSON)) {
                return error(lsWarning + ": " + loJSON.get("message"));
            }
            Date ldNow = poGRider.getServerDate();
            foMail.getModel().setTransactionStatus(MAIL_SENT);
            foMail.getModel().setPostedDate(ldNow);
            loJSON = foMail.saveRecord();
            if (!isSuccess(loJSON)) {
                return error(lsWarning + ": " + loJSON.get("message"));
            }
            return success("The email to the supplier was sent.");
        } catch (Exception ex) {
            LOG.log(Level.SEVERE, lsWarning, ex);
            return error(lsWarning + ": " + ex.getMessage());
        }
    }
}