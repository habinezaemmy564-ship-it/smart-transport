package Dbconnection;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.plaf.FontUIResource;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** INES Ruhengeri Housing Connect - landlords, INES students and an administrator.
 *  Features: multi-photo listings, favorites, reviews, chat with edit/delete,
 *  notifications, house location map (OpenStreetMap), reports and admin dashboard. */
public class connect {

    public static void main(String[] args) {
        try { UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName()); } catch (Exception ignored) {}
        for (Object k : Collections.list(UIManager.getDefaults().keys()))
            if (k.toString().endsWith(".font")) UIManager.put(k, new FontUIResource("Segoe UI", Font.PLAIN, 14));
        try { Dao.migrate(); }
        catch (Exception e) {
            JOptionPane.showMessageDialog(null, "Could not upgrade the database: " + e.getMessage()
                    + "\nMake sure XAMPP MySQL is running and the database 'ines_housing' exists.",
                    "Database", JOptionPane.ERROR_MESSAGE);
        }
        try { Dao.ensureAdmin(); }
        catch (Exception e) { System.err.println("Could not create admin account: " + e.getMessage()); }
        SwingUtilities.invokeLater(() -> new LoginFrame().setVisible(true));
    }

    record User(int id, String name, String email, String phone, String role) {}

    // =====================================================================
    // COLOURS
    // =====================================================================
    static class C {
        static final Color PRIMARY   = new Color(0x0F766E);
        static final Color PRIMARY_D = new Color(0x0B5D57);
        static final Color DARK      = new Color(0x134E4A);
        static final Color ACCENT    = new Color(0xD97706);
        static final Color ACCENT_L  = new Color(0xFBBF24);
        static final Color BG        = new Color(0xF1F5F9);
        static final Color TEXT      = new Color(0x1E293B);
        static final Color MUTED     = new Color(0x64748B);
        static final Color BORDER    = new Color(0xCBD5E1);
        static final Color ROW_ALT   = new Color(0xF0FDFA);
        static final Color SELECT    = new Color(0xB2F5EA);
        static final Color GREEN     = new Color(0x15803D);
        static final Color RED       = new Color(0xDC2626);
        static final Color BLUE      = new Color(0x2563EB);
        static final Color CHAT_BG   = new Color(0xE2F3F0);
        static final Color STAR      = new Color(0xF59E0B);
    }

    // =====================================================================
    // DATABASE CONNECTION
    // =====================================================================
    static class Db {
        static final String URL = "jdbc:mysql://localhost:3306/ines_housing"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        static final String USER = "root";
        static final String PASS = "";

        static Connection get() throws SQLException {
            return DriverManager.getConnection(URL, USER, PASS);
        }
    }

    // =====================================================================
    // DATA ACCESS
    // =====================================================================
    static class Dao {
        static final String STUDENT_DOMAIN = "@ines.ac.rw";
        static final String ADMIN_EMAIL = "admin@housing.rw";
        static final String ADMIN_PASS = "Admin@123";

        static String hash(String pw, String salt) {
            try {
                byte[] d = MessageDigest.getInstance("SHA-256").digest((salt + pw).getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(d);
            } catch (Exception e) { throw new RuntimeException(e); }
        }

        static List<Object[]> rows(String sql, Object... args) throws SQLException {
            try (Connection c = Db.get(); PreparedStatement p = c.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) p.setObject(i + 1, args[i]);
                ResultSet r = p.executeQuery();
                int n = r.getMetaData().getColumnCount();
                List<Object[]> out = new ArrayList<>();
                while (r.next()) {
                    Object[] row = new Object[n];
                    for (int i = 0; i < n; i++) row[i] = r.getObject(i + 1);
                    out.add(row);
                }
                return out;
            }
        }

        static int update(String sql, Object... args) throws SQLException {
            try (Connection c = Db.get(); PreparedStatement p = c.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) {
                    if (args[i] == null) p.setNull(i + 1, Types.NULL);
                    else p.setObject(i + 1, args[i]);
                }
                return p.executeUpdate();
            }
        }

        static long count(String sql, Object... args) throws SQLException {
            List<Object[]> r = rows(sql, args);
            return r.isEmpty() || r.get(0)[0] == null ? 0 : ((Number) r.get(0)[0]).longValue();
        }

        /** Creates the default administrator the first time the app runs. */
        static void ensureAdmin() throws SQLException {
            if (!rows("SELECT id FROM users WHERE role='ADMIN' LIMIT 1").isEmpty()) return;
            String salt = UUID.randomUUID().toString();
            update("INSERT INTO users(full_name,email,phone,salt,password_hash,role,verified,active) " +
                    "VALUES(?,?,?,?,?,?,1,1)",
                    "System Administrator", ADMIN_EMAIL, "0780000000", salt, hash(ADMIN_PASS, salt), "ADMIN");
        }

        /** Upgrades an older ines_housing database automatically (adds missing columns / tables). */
        static void migrate() throws SQLException {
            String[][] cols = {
                {"users", "verified", "TINYINT NOT NULL DEFAULT 0"},
                {"users", "active", "TINYINT NOT NULL DEFAULT 1"},
                {"users", "created_at", "TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP"},
                {"listings", "latitude", "DOUBLE NULL"},
                {"listings", "longitude", "DOUBLE NULL"},
                {"messages", "edited", "TINYINT NOT NULL DEFAULT 0"}
            };
            for (String[] c : cols) {
                if (count("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() " +
                        "AND TABLE_NAME=? AND COLUMN_NAME=?", c[0], c[1]) == 0)
                    update("ALTER TABLE " + c[0] + " ADD COLUMN " + c[1] + " " + c[2]);
            }
            // allow the ADMIN role if role was created as an ENUM
            List<Object[]> t = rows("SELECT DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() " +
                    "AND TABLE_NAME='users' AND COLUMN_NAME='role'");
            if (!t.isEmpty() && "enum".equalsIgnoreCase(String.valueOf(t.get(0)[0])))
                update("ALTER TABLE users MODIFY role VARCHAR(10) NOT NULL");
            update("CREATE TABLE IF NOT EXISTS notifications (" +
                    "id INT AUTO_INCREMENT PRIMARY KEY, user_id INT NOT NULL, message VARCHAR(500) NOT NULL, " +
                    "is_read TINYINT NOT NULL DEFAULT 0, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, " +
                    "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE) ENGINE=InnoDB");
            update("CREATE TABLE IF NOT EXISTS reports (" +
                    "id INT AUTO_INCREMENT PRIMARY KEY, listing_id INT NULL, listing_title VARCHAR(150), " +
                    "reporter_id INT NOT NULL, reason VARCHAR(60) NOT NULL, details TEXT, " +
                    "status VARCHAR(15) NOT NULL DEFAULT 'OPEN', created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, " +
                    "FOREIGN KEY (listing_id) REFERENCES listings(id) ON DELETE SET NULL, " +
                    "FOREIGN KEY (reporter_id) REFERENCES users(id) ON DELETE CASCADE) ENGINE=InnoDB");
        }

        // ---- accounts ----
        static void register(String name, String email, String phone, String pw, String role) throws Exception {
            email = email.trim().toLowerCase();
            if (name.isBlank() || phone.isBlank()) throw new Exception("Please fill in all fields.");
            if (pw.length() < 6) throw new Exception("Password must be at least 6 characters.");
            if (!email.matches("^[\\w.+-]+@[\\w.-]+\\.\\w+$")) throw new Exception("Enter a valid email address.");
            if (!role.equals("STUDENT") && !role.equals("LANDLORD")) throw new Exception("Invalid account type.");
            if (role.equals("STUDENT") && !email.endsWith(STUDENT_DOMAIN))
                throw new Exception("Students must register with their INES email (" + STUDENT_DOMAIN + ").");
            String salt = UUID.randomUUID().toString();
            try {
                update("INSERT INTO users(full_name,email,phone,salt,password_hash,role) VALUES(?,?,?,?,?,?)",
                        name.trim(), email, phone.trim(), salt, hash(pw, salt), role);
            } catch (SQLIntegrityConstraintViolationException e) {
                throw new Exception("That email is already registered.");
            }
        }

        static User login(String email, String pw) throws Exception {
            List<Object[]> r = rows("SELECT id,full_name,email,phone,role,salt,password_hash,active+0 " +
                    "FROM users WHERE email=?", email.trim().toLowerCase());
            if (r.isEmpty()) return null;
            Object[] u = r.get(0);
            if (!hash(pw, (String) u[5]).equals(u[6])) return null;
            if (((Number) u[7]).intValue() == 0)
                throw new Exception("This account has been suspended. Please contact the administrator.");
            return new User((Integer) u[0], (String) u[1], (String) u[2], (String) u[3], (String) u[4]);
        }

        static void changePassword(int userId, String oldPw, String newPw) throws Exception {
            if (newPw.length() < 6) throw new Exception("New password must be at least 6 characters.");
            List<Object[]> r = rows("SELECT salt,password_hash FROM users WHERE id=?", userId);
            if (r.isEmpty() || !hash(oldPw, (String) r.get(0)[0]).equals(r.get(0)[1]))
                throw new Exception("Current password is wrong.");
            String salt = UUID.randomUUID().toString();
            update("UPDATE users SET salt=?,password_hash=? WHERE id=?", salt, hash(newPw, salt), userId);
        }

        static boolean isVerified(int userId) throws SQLException {
            return count("SELECT COUNT(*) FROM users WHERE id=? AND verified=1", userId) > 0;
        }

        // ---- notifications ----
        static void push(int userId, String text) {
            try { update("INSERT INTO notifications(user_id,message) VALUES(?,?)", userId, text); }
            catch (Exception ignored) {}
        }

        static void pushAdmins(String text) {
            try { update("INSERT INTO notifications(user_id,message) SELECT id,? FROM users WHERE role='ADMIN'", text); }
            catch (Exception ignored) {}
        }

        static long unread(int userId) throws SQLException {
            return count("SELECT COUNT(*) FROM notifications WHERE user_id=? AND is_read=0", userId);
        }

        static List<Object[]> latestUnread(int userId) throws SQLException {
            return rows("SELECT message FROM notifications WHERE user_id=? AND is_read=0 ORDER BY id DESC LIMIT 1", userId);
        }

        static List<Object[]> notifications(int userId) throws SQLException {
            return rows("SELECT id,message,IF(is_read=1,'','NEW'),created_at FROM notifications " +
                    "WHERE user_id=? ORDER BY id DESC LIMIT 100", userId);
        }

        static void markAllRead(int userId) throws SQLException {
            update("UPDATE notifications SET is_read=1 WHERE user_id=?", userId);
        }

        static void clearNotifications(int userId) throws SQLException {
            update("DELETE FROM notifications WHERE user_id=?", userId);
        }

        // ---- landlord ----
        static void addListingWithPhotos(int landlordId, String title, String location,
                                         int price, String type, String desc,
                                         int bedrooms, int bathrooms, String amenities,
                                         Date availableFrom, String contactHours,
                                         List<byte[]> photos, List<String> captions,
                                         Double lat, Double lng) throws Exception {
            if (title.isBlank() || location.isBlank()) throw new Exception("Title and location are required.");
            if (price <= 0) throw new Exception("Rent must be greater than zero.");
            if (photos.isEmpty()) throw new Exception("Add at least one house photo.");

            try (Connection c = Db.get()) {
                c.setAutoCommit(false);
                try {
                    int listingId;
                    try (PreparedStatement p = c.prepareStatement(
                            "INSERT INTO listings(landlord_id,title,location,price,room_type,description," +
                            "bedrooms,bathrooms,amenities,available_from,contact_hours,photo,latitude,longitude) " +
                            "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        p.setInt(1, landlordId);
                        p.setString(2, title.trim());
                        p.setString(3, location.trim());
                        p.setInt(4, price);
                        p.setString(5, type);
                        p.setString(6, desc.trim());
                        p.setInt(7, bedrooms);
                        p.setInt(8, bathrooms);
                        p.setString(9, amenities == null ? "" : amenities);
                        p.setDate(10, availableFrom);
                        p.setString(11, contactHours == null ? "" : contactHours);
                        p.setBytes(12, photos.get(0));
                        if (lat == null || lng == null) {
                            p.setNull(13, Types.DOUBLE);
                            p.setNull(14, Types.DOUBLE);
                        } else {
                            p.setDouble(13, lat);
                            p.setDouble(14, lng);
                        }
                        p.executeUpdate();
                        ResultSet rs = p.getGeneratedKeys();
                        rs.next();
                        listingId = rs.getInt(1);
                    }
                    try (PreparedStatement p = c.prepareStatement(
                            "INSERT INTO listing_photos(listing_id,photo,caption,sort_order) VALUES(?,?,?,?)")) {
                        for (int i = 0; i < photos.size(); i++) {
                            p.setInt(1, listingId);
                            p.setBytes(2, photos.get(i));
                            p.setString(3, i < captions.size() ? captions.get(i) : "");
                            p.setInt(4, i);
                            p.addBatch();
                        }
                        p.executeBatch();
                    }
                    c.commit();
                } catch (Exception e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
        }

        static List<Object[]> myListings(int landlordId) throws SQLException {
            return rows("SELECT l.id,l.title,l.location,l.price,l.room_type,IF(l.available=1,'Yes','No')," +
                    "(SELECT COUNT(*) FROM listing_photos lp WHERE lp.listing_id=l.id),l.description," +
                    "IF(l.latitude IS NULL,'No','Yes') " +
                    "FROM listings l WHERE l.landlord_id=? ORDER BY l.id DESC", landlordId);
        }

        static void toggleAvailable(int listingId, int landlordId) throws SQLException {
            update("UPDATE listings SET available=NOT available WHERE id=? AND landlord_id=?", listingId, landlordId);
        }

        static void deleteListing(int listingId, int landlordId) throws SQLException {
            update("DELETE FROM listings WHERE id=? AND landlord_id=?", listingId, landlordId);
        }

        static void addPhotos(int listingId, List<byte[]> photos) throws SQLException {
            try (Connection c = Db.get();
                 PreparedStatement p = c.prepareStatement(
                         "INSERT INTO listing_photos(listing_id,photo,caption,sort_order) VALUES(?,?,?,?)")) {
                int base = photoCount(listingId);
                for (int i = 0; i < photos.size(); i++) {
                    p.setInt(1, listingId);
                    p.setBytes(2, photos.get(i));
                    p.setString(3, "");
                    p.setInt(4, base + i);
                    p.addBatch();
                }
                p.executeBatch();
            }
        }

        static byte[] photo(int listingId) throws SQLException {
            List<Object[]> r = rows("SELECT photo FROM listings WHERE id=?", listingId);
            return r.isEmpty() ? null : (byte[]) r.get(0)[0];
        }

        static List<byte[]> listingPhotos(int listingId) throws SQLException {
            List<Object[]> rows = rows(
                    "SELECT photo FROM listing_photos WHERE listing_id=? ORDER BY sort_order, id", listingId);
            List<byte[]> out = new ArrayList<>();
            for (Object[] r : rows) if (r[0] != null) out.add((byte[]) r[0]);
            if (out.isEmpty()) {
                byte[] cover = photo(listingId);
                if (cover != null) out.add(cover);
            }
            return out;
        }

        static List<String> listingCaptions(int listingId) throws SQLException {
            List<Object[]> rows = rows(
                    "SELECT caption FROM listing_photos WHERE listing_id=? ORDER BY sort_order, id", listingId);
            List<String> out = new ArrayList<>();
            for (Object[] r : rows) out.add(r[0] == null ? "" : (String) r[0]);
            return out;
        }

        static int photoCount(int listingId) throws SQLException {
            List<Object[]> r = rows("SELECT COUNT(*) FROM listing_photos WHERE listing_id=?", listingId);
            return r.isEmpty() ? 0 : ((Number) r.get(0)[0]).intValue();
        }

        // ---- map location ----
        static double[] coords(int listingId) throws SQLException {
            List<Object[]> r = rows("SELECT latitude,longitude FROM listings WHERE id=?", listingId);
            if (r.isEmpty() || r.get(0)[0] == null || r.get(0)[1] == null) return null;
            return new double[]{((Number) r.get(0)[0]).doubleValue(), ((Number) r.get(0)[1]).doubleValue()};
        }

        static void setLocation(int listingId, int landlordId, double lat, double lng) throws SQLException {
            update("UPDATE listings SET latitude=?,longitude=? WHERE id=? AND landlord_id=?",
                    lat, lng, listingId, landlordId);
        }

        // ---- inquiries ----
        static List<Object[]> landlordInquiries(int landlordId) throws SQLException {
            return rows("SELECT i.id,l.title,s.full_name,s.phone,i.message,i.status,i.created_at " +
                    "FROM inquiries i JOIN listings l ON l.id=i.listing_id JOIN users s ON s.id=i.student_id " +
                    "WHERE l.landlord_id=? ORDER BY i.id DESC", landlordId);
        }

        static void setInquiryStatus(int inquiryId, String status, int landlordId) throws SQLException {
            List<Object[]> info = rows("SELECT i.student_id,l.title FROM inquiries i " +
                    "JOIN listings l ON l.id=i.listing_id WHERE i.id=? AND l.landlord_id=?", inquiryId, landlordId);
            int n = update("UPDATE inquiries i JOIN listings l ON l.id=i.listing_id SET i.status=? " +
                    "WHERE i.id=? AND l.landlord_id=?", status, inquiryId, landlordId);
            if (n > 0 && !info.isEmpty())
                push(((Number) info.get(0)[0]).intValue(),
                        "Your inquiry on \"" + info.get(0)[1] + "\" was " + status.toLowerCase() + ".");
        }

        // ---- student ----
        static List<Object[]> search(String location, int maxPrice, boolean verifiedOnly) throws SQLException {
            return rows("SELECT l.id,l.title,l.location,l.price,l.room_type," +
                    "CONCAT(u.full_name,IF(u.verified=1,' [Verified]',''))," +
                    "(SELECT COUNT(*) FROM listing_photos lp WHERE lp.listing_id=l.id),l.description " +
                    "FROM listings l JOIN users u ON u.id=l.landlord_id " +
                    "WHERE l.available=1 AND u.active=1 " + (verifiedOnly ? "AND u.verified=1 " : "") +
                    "AND l.location LIKE ? AND l.price<=? ORDER BY l.id DESC",
                    "%" + location.trim() + "%", maxPrice);
        }

        static void sendInquiry(int listingId, int studentId, String message) throws Exception {
            if (message == null || message.isBlank()) throw new Exception("Write a short message to the landlord.");
            if (rows("SELECT id FROM listings WHERE id=? AND available=1", listingId).isEmpty())
                throw new Exception("This room is no longer available.");
            update("INSERT INTO inquiries(listing_id,student_id,message) VALUES(?,?,?)",
                    listingId, studentId, message.trim());
            List<Object[]> info = rows("SELECT l.landlord_id,l.title,(SELECT full_name FROM users WHERE id=?) " +
                    "FROM listings l WHERE l.id=?", studentId, listingId);
            if (!info.isEmpty())
                push(((Number) info.get(0)[0]).intValue(),
                        "New inquiry from " + info.get(0)[2] + " on \"" + info.get(0)[1] + "\".");
        }

        static List<Object[]> studentInquiries(int studentId) throws SQLException {
            return rows("SELECT i.id,l.title,l.location,u.full_name," +
                    "IF(i.status='ACCEPTED',u.phone,'(hidden until accepted)'),i.message,i.status " +
                    "FROM inquiries i JOIN listings l ON l.id=i.listing_id JOIN users u ON u.id=l.landlord_id " +
                    "WHERE i.student_id=? ORDER BY i.id DESC", studentId);
        }

        // ---- favorites ----
        static void toggleFavorite(int studentId, int listingId) throws SQLException {
            if (!rows("SELECT id FROM favorites WHERE student_id=? AND listing_id=?",
                    studentId, listingId).isEmpty()) {
                update("DELETE FROM favorites WHERE student_id=? AND listing_id=?", studentId, listingId);
            } else {
                update("INSERT INTO favorites(student_id,listing_id) VALUES(?,?)", studentId, listingId);
            }
        }

        static List<Object[]> myFavorites(int studentId) throws SQLException {
            return rows("SELECT l.id,l.title,l.location,l.price,l.room_type," +
                    "CONCAT(u.full_name,IF(u.verified=1,' [Verified]',''))," +
                    "(SELECT COUNT(*) FROM listing_photos lp WHERE lp.listing_id=l.id),l.description " +
                    "FROM favorites f JOIN listings l ON l.id=f.listing_id " +
                    "JOIN users u ON u.id=l.landlord_id WHERE f.student_id=? ORDER BY f.id DESC", studentId);
        }

        // ---- reviews ----
        static void addReview(int listingId, int studentId, int rating, String comment) throws Exception {
            if (rating < 1 || rating > 5) throw new Exception("Rating must be 1-5 stars.");
            if (rows("SELECT i.id FROM inquiries i WHERE i.student_id=? AND i.listing_id=? AND i.status='ACCEPTED'",
                    studentId, listingId).isEmpty())
                throw new Exception("You can only review listings you have rented (accepted inquiry).");
            update("INSERT INTO reviews(listing_id,student_id,rating,comment) VALUES(?,?,?,?)",
                    listingId, studentId, rating, comment);
        }

        static List<Object[]> listingReviews(int listingId) throws SQLException {
            return rows("SELECT u.full_name,r.rating,r.comment,r.created_at " +
                    "FROM reviews r JOIN users u ON u.id=r.student_id " +
                    "WHERE r.listing_id=? ORDER BY r.id DESC", listingId);
        }

        // ---- discussion ----
        static List<Object[]> messages(int inquiryId, int userId) throws SQLException {
            return rows("SELECT m.id,u.full_name,m.sender_id,m.body,m.created_at,m.edited+0 " +
                    "FROM messages m JOIN users u ON u.id=m.sender_id " +
                    "JOIN inquiries i ON i.id=m.inquiry_id JOIN listings l ON l.id=i.listing_id " +
                    "WHERE m.inquiry_id=? AND (i.student_id=? OR l.landlord_id=?) ORDER BY m.id",
                    inquiryId, userId, userId);
        }

        static void sendMessage(int inquiryId, int userId, String body) throws Exception {
            if (body.length() > 1000) body = body.substring(0, 1000);
            int n = update("INSERT INTO messages(inquiry_id,sender_id,body) " +
                    "SELECT i.id,?,? FROM inquiries i JOIN listings l ON l.id=i.listing_id " +
                    "WHERE i.id=? AND (i.student_id=? OR l.landlord_id=?)",
                    userId, body, inquiryId, userId, userId);
            if (n == 0) throw new Exception("You cannot post in this discussion.");
            List<Object[]> o = rows("SELECT IF(i.student_id=?,l.landlord_id,i.student_id),l.title," +
                    "(SELECT full_name FROM users WHERE id=?) FROM inquiries i " +
                    "JOIN listings l ON l.id=i.listing_id WHERE i.id=?", userId, userId, inquiryId);
            if (!o.isEmpty())
                push(((Number) o.get(0)[0]).intValue(),
                        "New message from " + o.get(0)[2] + " about \"" + o.get(0)[1] + "\".");
        }

        static void editMessage(int messageId, int userId, String body) throws Exception {
            if (body == null || body.isBlank()) throw new Exception("Message cannot be empty.");
            if (body.length() > 1000) body = body.substring(0, 1000);
            int n = update("UPDATE messages SET body=?, edited=1 WHERE id=? AND sender_id=?",
                    body.trim(), messageId, userId);
            if (n == 0) throw new Exception("You can only edit your own messages.");
        }

        static void deleteMessage(int messageId, int userId) throws Exception {
            int n = update("DELETE FROM messages WHERE id=? AND sender_id=?", messageId, userId);
            if (n == 0) throw new Exception("You can only delete your own messages.");
        }

        // ---- reports ----
        static void reportListing(int listingId, int studentId, String reason, String details) throws Exception {
            if (reason == null || reason.isBlank()) throw new Exception("Choose a reason.");
            if (!rows("SELECT id FROM reports WHERE listing_id=? AND reporter_id=? AND status='OPEN'",
                    listingId, studentId).isEmpty())
                throw new Exception("You already reported this listing. The administrator will review it.");
            List<Object[]> t = rows("SELECT title FROM listings WHERE id=?", listingId);
            if (t.isEmpty()) throw new Exception("This listing no longer exists.");
            update("INSERT INTO reports(listing_id,listing_title,reporter_id,reason,details) VALUES(?,?,?,?,?)",
                    listingId, t.get(0)[0], studentId, reason, details == null ? "" : details.trim());
            pushAdmins("New report (" + reason + ") on \"" + t.get(0)[0] + "\".");
        }

        static List<Object[]> reports(boolean openOnly) throws SQLException {
            return rows("SELECT r.id,COALESCE(l.title,r.listing_title),COALESCE(ll.full_name,'(deleted)')," +
                    "rp.full_name,r.reason,r.details,r.status,r.created_at " +
                    "FROM reports r LEFT JOIN listings l ON l.id=r.listing_id " +
                    "LEFT JOIN users ll ON ll.id=l.landlord_id JOIN users rp ON rp.id=r.reporter_id " +
                    (openOnly ? "WHERE r.status='OPEN' " : "") +
                    "ORDER BY (r.status='OPEN') DESC, r.id DESC");
        }

        static Integer reportListingId(int reportId) throws SQLException {
            List<Object[]> r = rows("SELECT listing_id FROM reports WHERE id=?", reportId);
            return r.isEmpty() || r.get(0)[0] == null ? null : ((Number) r.get(0)[0]).intValue();
        }

        static void setReportStatus(int reportId, String status) throws SQLException {
            List<Object[]> r = rows("SELECT reporter_id,COALESCE(listing_title,'a listing') FROM reports WHERE id=?",
                    reportId);
            update("UPDATE reports SET status=? WHERE id=?", status, reportId);
            if (!r.isEmpty())
                push(((Number) r.get(0)[0]).intValue(), "Your report on \"" + r.get(0)[1]
                        + "\" was reviewed by the administrator (" + status.replace('_', ' ').toLowerCase() + ").");
        }

        static Integer landlordOfListing(int listingId) throws SQLException {
            List<Object[]> r = rows("SELECT landlord_id FROM listings WHERE id=?", listingId);
            return r.isEmpty() ? null : ((Number) r.get(0)[0]).intValue();
        }

        // ---- administrator ----
        static List<Object[]> accounts(String query, String role) throws SQLException {
            String q = "%" + (query == null ? "" : query.trim()) + "%";
            String sql = "SELECT u.id,u.full_name,u.email,u.phone,u.role,IF(u.verified=1,'Yes','No')," +
                    "IF(u.active=1,'Yes','No'),(SELECT COUNT(*) FROM listings l WHERE l.landlord_id=u.id)," +
                    "u.created_at FROM users u WHERE (u.full_name LIKE ? OR u.email LIKE ?) " +
                    (role == null ? "" : "AND u.role=? ") + "ORDER BY u.id DESC";
            return role == null ? rows(sql, q, q) : rows(sql, q, q, role);
        }

        static void setVerified(int userId, boolean verified) throws Exception {
            int n = update("UPDATE users SET verified=? WHERE id=? AND role='LANDLORD'", verified ? 1 : 0, userId);
            if (n == 0 && !isLandlord(userId)) throw new Exception("Only landlord accounts can be verified.");
            push(userId, verified
                    ? "Congratulations! The administrator verified your landlord account."
                    : "Your landlord verification was revoked by the administrator.");
        }

        private static boolean isLandlord(int userId) throws SQLException {
            return count("SELECT COUNT(*) FROM users WHERE id=? AND role='LANDLORD'", userId) > 0;
        }

        static void setActive(int userId, boolean active) throws Exception {
            int n = update("UPDATE users SET active=? WHERE id=? AND role<>'ADMIN'", active ? 1 : 0, userId);
            if (n == 0) throw new Exception("Administrator accounts cannot be changed here.");
        }

        static String resetPassword(int userId) throws Exception {
            String chars = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
            java.util.Random rnd = new java.security.SecureRandom();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(chars.charAt(rnd.nextInt(chars.length())));
            String salt = UUID.randomUUID().toString();
            int n = update("UPDATE users SET salt=?,password_hash=? WHERE id=? AND role<>'ADMIN'",
                    salt, hash(sb.toString(), salt), userId);
            if (n == 0) throw new Exception("Administrator passwords cannot be reset here.");
            return sb.toString();
        }

        static void deleteUser(int userId) throws Exception {
            int n = update("DELETE FROM users WHERE id=? AND role<>'ADMIN'", userId);
            if (n == 0) throw new Exception("Administrator accounts cannot be deleted.");
        }

        static List<Object[]> adminListings() throws SQLException {
            return rows("SELECT l.id,l.title,l.location,l.price,l.room_type,u.full_name," +
                    "IF(u.verified=1,'Yes','No'),IF(l.available=1,'Yes','No')," +
                    "(SELECT COUNT(*) FROM reports r WHERE r.listing_id=l.id AND r.status='OPEN'),l.description " +
                    "FROM listings l JOIN users u ON u.id=l.landlord_id ORDER BY 9 DESC, l.id DESC");
        }

        static void adminRemoveListing(int listingId) throws SQLException {
            List<Object[]> r = rows("SELECT landlord_id,title FROM listings WHERE id=?", listingId);
            update("UPDATE reports SET status='ACTION_TAKEN' WHERE listing_id=? AND status='OPEN'", listingId);
            update("DELETE FROM listings WHERE id=?", listingId);
            if (!r.isEmpty())
                push(((Number) r.get(0)[0]).intValue(),
                        "Your listing \"" + r.get(0)[1] + "\" was removed by the administrator.");
        }

        static Map<String, String> stats() throws SQLException {
            Map<String, String> m = new LinkedHashMap<>();
            long landlords = count("SELECT COUNT(*) FROM users WHERE role='LANDLORD'");
            long verified = count("SELECT COUNT(*) FROM users WHERE role='LANDLORD' AND verified=1");
            m.put("Students", String.valueOf(count("SELECT COUNT(*) FROM users WHERE role='STUDENT'")));
            m.put("Landlords", landlords + " (" + verified + " verified)");
            m.put("Suspended accounts", String.valueOf(count("SELECT COUNT(*) FROM users WHERE active=0")));
            m.put("New users (7 days)", String.valueOf(
                    count("SELECT COUNT(*) FROM users WHERE created_at >= NOW() - INTERVAL 7 DAY")));
            m.put("Listings", String.valueOf(count("SELECT COUNT(*) FROM listings")));
            m.put("Available now", String.valueOf(count("SELECT COUNT(*) FROM listings WHERE available=1")));
            m.put("Taken", String.valueOf(count("SELECT COUNT(*) FROM listings WHERE available=0")));
            m.put("With map location", String.valueOf(count("SELECT COUNT(*) FROM listings WHERE latitude IS NOT NULL")));
            m.put("Inquiries", String.valueOf(count("SELECT COUNT(*) FROM inquiries")));
            m.put("Pending inquiries", String.valueOf(count("SELECT COUNT(*) FROM inquiries WHERE status='PENDING'")));
            m.put("Accepted inquiries", String.valueOf(count("SELECT COUNT(*) FROM inquiries WHERE status='ACCEPTED'")));
            m.put("Rejected inquiries", String.valueOf(count("SELECT COUNT(*) FROM inquiries WHERE status='REJECTED'")));
            m.put("Messages sent", String.valueOf(count("SELECT COUNT(*) FROM messages")));
            m.put("Favorites saved", String.valueOf(count("SELECT COUNT(*) FROM favorites")));
            List<Object[]> avg = rows("SELECT COUNT(*),ROUND(AVG(rating),1) FROM reviews");
            Object a = avg.get(0)[1];
            m.put("Reviews (avg stars)", avg.get(0)[0] + (a == null ? "" : " (" + a + ")"));
            m.put("Open reports", String.valueOf(count("SELECT COUNT(*) FROM reports WHERE status='OPEN'")));
            return m;
        }

        static List<Object[]> areaStats() throws SQLException {
            return rows("SELECT 0,location,COUNT(*),ROUND(AVG(price)) FROM listings " +
                    "GROUP BY location ORDER BY COUNT(*) DESC LIMIT 10");
        }
    }

    // =====================================================================
    // IMAGE HELPER
    // =====================================================================
    static class Img {
        static byte[] prepare(File f) throws Exception {
            if (f.length() > 15_000_000) throw new Exception("Photo is too large (max 15 MB).");
            BufferedImage src = ImageIO.read(f);
            if (src == null) throw new Exception("That file is not a valid image. Use JPG or PNG.");
            double s = Math.min(1.0, 900.0 / Math.max(src.getWidth(), src.getHeight()));
            int w = Math.max(1, (int) (src.getWidth() * s)), h = Math.max(1, (int) (src.getHeight() * s));
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, w, h, null);
            g.dispose();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            ImageIO.write(out, "jpg", bo);
            return bo.toByteArray();
        }
    }

    // =====================================================================
    // STYLED COMPONENTS
    // =====================================================================
    static class Btn extends JButton {
        private Color base;
        private boolean hover;

        Btn(String text, Color base) {
            super(text);
            this.base = base;
            setForeground(Color.WHITE);
            setFont(getFont().deriveFont(Font.BOLD));
            setContentAreaFilled(false);
            setFocusPainted(false);
            setOpaque(false);
            setBorder(new EmptyBorder(9, 16, 9, 16));
            setCursor(new Cursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        void setBase(Color c) { this.base = c; repaint(); }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(!isEnabled() ? Color.GRAY : (hover ? base.darker() : base));
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static class Bubble extends JPanel {
        private final Color bg;
        Bubble(String html, Color bg, Color fg) {
            this.bg = bg;
            setOpaque(false);
            setLayout(new BorderLayout());
            setBorder(new EmptyBorder(8, 12, 8, 12));
            JLabel l = new JLabel(html);
            l.setForeground(fg);
            add(l);
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(bg);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 20, 20);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static class PhotoPanel extends JPanel {
        private final JLabel img = new JLabel("", SwingConstants.CENTER);
        private final JTextArea info = new JTextArea(7, 20);
        private final JLabel count = new JLabel("");

        PhotoPanel() {
            super(new BorderLayout(0, 8));
            setBackground(Color.WHITE);
            setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(C.BORDER, 1, true), new EmptyBorder(10, 10, 10, 10)));
            setPreferredSize(new Dimension(350, 100));
            img.setOpaque(true);
            img.setBackground(C.BG);
            img.setForeground(C.MUTED);
            img.setPreferredSize(new Dimension(320, 240));
            count.setForeground(C.ACCENT);
            count.setFont(count.getFont().deriveFont(Font.BOLD, 12f));
            count.setHorizontalAlignment(SwingConstants.CENTER);
            info.setEditable(false);
            info.setLineWrap(true);
            info.setWrapStyleWord(true);
            info.setBackground(Color.WHITE);
            info.setForeground(C.TEXT);

            JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);
            top.add(img, BorderLayout.CENTER);
            top.add(count, BorderLayout.SOUTH);

            JScrollPane sp = new JScrollPane(info);
            sp.setBorder(null);
            add(top, BorderLayout.NORTH);
            add(sp, BorderLayout.CENTER);
            display(null, "Select a listing to see its photo and details.", 0);
        }

        void display(byte[] data, String details) { display(data, details, data == null ? 0 : 1); }

        void display(byte[] data, String details, int photoCount) {
            info.setText(details);
            info.setCaretPosition(0);
            count.setText(photoCount > 0 ? photoCount + " photo(s) - click 'View all photos'" : "");
            if (data == null) { img.setIcon(null); img.setText("No photo uploaded"); return; }
            try {
                BufferedImage b = ImageIO.read(new ByteArrayInputStream(data));
                if (b == null) { img.setIcon(null); img.setText("No photo uploaded"); return; }
                double s = Math.min(320.0 / b.getWidth(), 240.0 / b.getHeight());
                img.setText(null);
                img.setIcon(new ImageIcon(b.getScaledInstance(
                        Math.max(1, (int) (b.getWidth() * s)),
                        Math.max(1, (int) (b.getHeight() * s)), Image.SCALE_SMOOTH)));
            } catch (Exception e) { img.setIcon(null); img.setText("Cannot show photo"); }
        }
    }

    // =====================================================================
    // MULTI-PHOTO GALLERY (landlord upload widget)
    // =====================================================================
    static class PhotoGallery extends JPanel {
        static final int MAX_PHOTOS = 8;
        private final List<PhotoEntry> entries = new ArrayList<>();
        private final JPanel strip = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));

        static class PhotoEntry {
            File file;
            byte[] data;
            String caption = "";
            PhotoEntry(File f) { this.file = f; }
        }

        PhotoGallery() {
            super(new BorderLayout(0, 6));
            setOpaque(false);
            strip.setOpaque(false);

            JScrollPane sp = new JScrollPane(strip);
            sp.setBorder(new LineBorder(C.BORDER, 1, true));
            sp.setPreferredSize(new Dimension(600, 145));
            sp.getViewport().setBackground(Color.WHITE);
            sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);

            JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
            bar.setOpaque(false);
            Btn addBtn = new Btn("+ Add photos (max " + MAX_PHOTOS + ")", C.BLUE);
            addBtn.addActionListener(e -> chooseFiles());
            Btn clearBtn = new Btn("Clear all", C.RED);
            clearBtn.addActionListener(e -> { entries.clear(); refreshStrip(); });
            JLabel hint = new JLabel("Tip: the first photo becomes the cover image");
            hint.setForeground(C.MUTED);
            hint.setFont(hint.getFont().deriveFont(Font.ITALIC, 11f));
            bar.add(addBtn); bar.add(clearBtn); bar.add(hint);

            add(bar, BorderLayout.NORTH);
            add(sp, BorderLayout.CENTER);
            refreshStrip();
        }

        private void chooseFiles() {
            JFileChooser fc = new JFileChooser();
            fc.setMultiSelectionEnabled(true);
            fc.setFileFilter(new FileNameExtensionFilter("Images (JPG, PNG, GIF)", "jpg", "jpeg", "png", "gif"));
            if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            for (File f : fc.getSelectedFiles()) {
                if (entries.size() >= MAX_PHOTOS) {
                    JOptionPane.showMessageDialog(this, "Maximum " + MAX_PHOTOS + " photos per listing.");
                    break;
                }
                try {
                    PhotoEntry pe = new PhotoEntry(f);
                    pe.data = Img.prepare(f);
                    entries.add(pe);
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(this, "Skipped " + f.getName() + ": " + ex.getMessage());
                }
            }
            refreshStrip();
        }

        private void refreshStrip() {
            strip.removeAll();
            if (entries.isEmpty()) {
                JLabel empty = new JLabel("No photos selected yet - click 'Add photos'");
                empty.setForeground(C.MUTED);
                empty.setBorder(new EmptyBorder(40, 20, 0, 0));
                strip.add(empty);
            }
            for (int i = 0; i < entries.size(); i++) strip.add(card(entries.get(i), i));
            strip.revalidate();
            strip.repaint();
        }

        private JPanel card(PhotoEntry pe, int index) {
            JPanel c = new JPanel(new BorderLayout(0, 2));
            c.setBackground(Color.WHITE);
            c.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(C.BORDER, 1, true), new EmptyBorder(4, 4, 4, 4)));
            c.setPreferredSize(new Dimension(120, 138));

            JLabel img = new JLabel("", SwingConstants.CENTER);
            img.setOpaque(true);
            img.setBackground(C.BG);
            img.setPreferredSize(new Dimension(110, 76));
            try {
                BufferedImage b = ImageIO.read(new ByteArrayInputStream(pe.data));
                double s = Math.min(110.0 / b.getWidth(), 76.0 / b.getHeight());
                img.setIcon(new ImageIcon(b.getScaledInstance(
                        (int) (b.getWidth() * s), (int) (b.getHeight() * s), Image.SCALE_SMOOTH)));
            } catch (Exception ignored) {}

            JPanel imgWrap = new JPanel(new BorderLayout());
            imgWrap.setOpaque(false);
            imgWrap.add(img, BorderLayout.CENTER);
            if (index == 0) {
                JLabel cover = new JLabel("COVER", SwingConstants.CENTER);
                cover.setOpaque(true);
                cover.setBackground(C.ACCENT);
                cover.setForeground(Color.WHITE);
                cover.setFont(cover.getFont().deriveFont(Font.BOLD, 9f));
                imgWrap.add(cover, BorderLayout.SOUTH);
            }
            c.add(imgWrap, BorderLayout.CENTER);

            JTextField cap = new JTextField(pe.caption, 10);
            cap.setFont(cap.getFont().deriveFont(10f));
            cap.setBorder(new EmptyBorder(2, 4, 2, 4));
            cap.setToolTipText("Caption (optional)");
            cap.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                public void insertUpdate(javax.swing.event.DocumentEvent e) { pe.caption = cap.getText(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { pe.caption = cap.getText(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) { pe.caption = cap.getText(); }
            });

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.CENTER, 2, 0));
            actions.setOpaque(false);
            JButton left = smallBtn("<", C.MUTED);
            JButton right = smallBtn(">", C.MUTED);
            JButton del = smallBtn("x", C.RED);
            left.setEnabled(index > 0);
            right.setEnabled(index < entries.size() - 1);
            left.addActionListener(e -> swap(index, index - 1));
            right.addActionListener(e -> swap(index, index + 1));
            del.addActionListener(e -> { entries.remove(pe); refreshStrip(); });
            actions.add(left); actions.add(right); actions.add(del);

            JPanel bottom = new JPanel(new BorderLayout());
            bottom.setOpaque(false);
            bottom.add(cap, BorderLayout.CENTER);
            bottom.add(actions, BorderLayout.SOUTH);
            c.add(bottom, BorderLayout.SOUTH);
            return c;
        }

        private JButton smallBtn(String txt, Color col) {
            JButton b = new JButton(txt);
            b.setForeground(col);
            b.setFont(b.getFont().deriveFont(Font.BOLD, 10f));
            b.setMargin(new Insets(0, 4, 0, 4));
            b.setFocusPainted(false);
            b.setContentAreaFilled(false);
            b.setCursor(new Cursor(Cursor.HAND_CURSOR));
            return b;
        }

        private void swap(int a, int b) {
            PhotoEntry pa = entries.get(a), pb = entries.get(b);
            entries.set(a, pb); entries.set(b, pa);
            refreshStrip();
        }

        List<PhotoEntry> getEntries() { return entries; }
        void clear() { entries.clear(); refreshStrip(); }
    }

    // =====================================================================
    // MAP (OpenStreetMap tiles, needs internet) - pan with mouse, wheel to zoom
    // =====================================================================
    static class MapPanel extends JPanel {
        private static final int TILE = 256;
        static final double DEF_LAT = -1.4998, DEF_LNG = 29.6350;   // Musanze / Ruhengeri

        private static final Map<String, BufferedImage> CACHE = Collections.synchronizedMap(
                new LinkedHashMap<String, BufferedImage>(128, 0.75f, true) {
                    @Override protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> e) {
                        return size() > 250;
                    }
                });
        private static final Set<String> LOADING = ConcurrentHashMap.newKeySet();
        private static final Map<String, Long> FAILED = new ConcurrentHashMap<>();
        private static final ExecutorService POOL = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        private static volatile boolean netFailed;

        private int zoom = 15;
        private double cx, cy;          // centre in world pixels at current zoom
        private double[] mark;          // {lat, lng}
        private final boolean pickMode;
        private Consumer<double[]> onPick;
        private Point last, press;
        private boolean moved;

        MapPanel(boolean pickMode) {
            this.pickMode = pickMode;
            setPreferredSize(new Dimension(560, 300));
            setBackground(new Color(0xE5E7EB));
            setCursor(Cursor.getPredefinedCursor(pickMode ? Cursor.CROSSHAIR_CURSOR : Cursor.MOVE_CURSOR));
            centerOn(DEF_LAT, DEF_LNG);
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { press = e.getPoint(); last = press; moved = false; }
                @Override public void mouseDragged(MouseEvent e) {
                    cx -= e.getX() - last.x;
                    cy -= e.getY() - last.y;
                    last = e.getPoint();
                    if (press.distance(e.getPoint()) > 4) moved = true;
                    repaint();
                }
                @Override public void mouseReleased(MouseEvent e) {
                    if (pickMode && !moved) {
                        mark = toLatLng(cx - getWidth() / 2.0 + e.getX(), cy - getHeight() / 2.0 + e.getY());
                        if (onPick != null) onPick.accept(mark);
                        repaint();
                    }
                }
                @Override public void mouseWheelMoved(MouseWheelEvent e) { zoomBy(e.getWheelRotation() < 0 ? 1 : -1); }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
            addMouseWheelListener(ma);
        }

        void setOnPick(Consumer<double[]> c) { this.onPick = c; }
        double[] getMark() { return mark; }
        void clearMark() { mark = null; repaint(); }

        void setMark(double lat, double lng) {
            mark = new double[]{lat, lng};
            zoom = 16;
            centerOn(lat, lng);
        }

        void centerOn(double lat, double lng) {
            double[] w = toWorld(lat, lng);
            cx = w[0];
            cy = w[1];
            repaint();
        }

        void zoomBy(int d) {
            int nz = Math.max(3, Math.min(19, zoom + d));
            if (nz == zoom) return;
            double[] ll = toLatLng(cx, cy);
            zoom = nz;
            double[] w = toWorld(ll[0], ll[1]);
            cx = w[0];
            cy = w[1];
            repaint();
        }

        private double worldSize() { return TILE * Math.pow(2, zoom); }

        private double[] toWorld(double lat, double lng) {
            double n = worldSize();
            double s = Math.sin(Math.toRadians(lat));
            return new double[]{(lng + 180) / 360 * n, (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n};
        }

        private double[] toLatLng(double x, double y) {
            double n = worldSize();
            return new double[]{Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y / n)))), x / n * 360 - 180};
        }

        private void load(String key) {
            Long failedAt = FAILED.get(key);
            if (failedAt != null && System.currentTimeMillis() - failedAt < 15000) return;
            if (!LOADING.add(key)) return;
            POOL.submit(() -> {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL("https://tile.openstreetmap.org/" + key + ".png").openConnection();
                    c.setRequestProperty("User-Agent", "INESHousingConnect/1.0 (student project)");
                    c.setConnectTimeout(6000);
                    c.setReadTimeout(8000);
                    try (InputStream in = c.getInputStream()) {
                        BufferedImage b = ImageIO.read(in);
                        if (b != null) { CACHE.put(key, b); netFailed = false; FAILED.remove(key); }
                    }
                } catch (Exception e) {
                    netFailed = true;
                    FAILED.put(key, System.currentTimeMillis());
                } finally {
                    LOADING.remove(key);
                    SwingUtilities.invokeLater(this::repaint);
                }
            });
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            double ox = cx - w / 2.0, oy = cy - h / 2.0;
            int n = 1 << zoom;
            int tx0 = (int) Math.floor(ox / TILE), tx1 = (int) Math.floor((ox + w) / TILE);
            int ty0 = (int) Math.floor(oy / TILE), ty1 = (int) Math.floor((oy + h) / TILE);
            for (int ty = ty0; ty <= ty1; ty++) {
                if (ty < 0 || ty >= n) continue;
                for (int tx = tx0; tx <= tx1; tx++) {
                    int wx = ((tx % n) + n) % n;
                    String key = zoom + "/" + wx + "/" + ty;
                    int px = (int) Math.round(tx * (double) TILE - ox), py = (int) Math.round(ty * (double) TILE - oy);
                    BufferedImage img = CACHE.get(key);
                    if (img != null) g2.drawImage(img, px, py, null);
                    else { g2.setColor(new Color(0xD1D5DB)); g2.drawRect(px, py, TILE, TILE); load(key); }
                }
            }
            if (mark != null) {
                double[] mw = toWorld(mark[0], mark[1]);
                int mx = (int) Math.round(mw[0] - ox), my = (int) Math.round(mw[1] - oy);
                g2.setColor(new Color(0, 0, 0, 60));
                g2.fillOval(mx - 6, my - 3, 12, 6);
                g2.setColor(C.RED);
                g2.fillPolygon(new int[]{mx - 8, mx + 8, mx}, new int[]{my - 20, my - 20, my}, 3);
                g2.fillOval(mx - 11, my - 36, 22, 22);
                g2.setColor(Color.WHITE);
                g2.fillOval(mx - 4, my - 29, 8, 8);
            }
            g2.setFont(g2.getFont().deriveFont(Font.PLAIN, 10f));
            g2.setColor(new Color(255, 255, 255, 200));
            g2.fillRect(w - 170, h - 16, 170, 16);
            g2.setColor(C.TEXT);
            g2.drawString("(c) OpenStreetMap contributors", w - 166, h - 4);
            if (pickMode) {
                g2.setColor(new Color(0, 0, 0, 150));
                g2.fillRoundRect(8, 8, 260, 24, 10, 10);
                g2.setColor(Color.WHITE);
                g2.drawString("Click on the map to place the house marker", 16, 24);
            }
            if (netFailed) {
                g2.setColor(new Color(0, 0, 0, 170));
                g2.fillRoundRect(w / 2 - 150, h / 2 - 16, 300, 32, 12, 12);
                g2.setColor(Color.WHITE);
                g2.setFont(g2.getFont().deriveFont(Font.BOLD, 12f));
                g2.drawString("Map tiles need an internet connection", w / 2 - 125, h / 2 + 5);
            }
            g2.dispose();
        }

        void openInBrowser() {
            double lat = mark != null ? mark[0] : DEF_LAT, lng = mark != null ? mark[1] : DEF_LNG;
            try {
                Desktop.getDesktop().browse(URI.create("https://www.openstreetmap.org/?mlat=" + lat
                        + "&mlon=" + lng + "#map=17/" + lat + "/" + lng));
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Could not open the browser: " + ex.getMessage());
            }
        }

        /** Map plus zoom / browser buttons underneath. */
        JPanel withControls() {
            JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
            bar.setOpaque(false);
            Btn in = new Btn("+", C.BLUE), out = new Btn("-", C.BLUE), web = new Btn("Open in browser", C.ACCENT);
            in.addActionListener(e -> zoomBy(1));
            out.addActionListener(e -> zoomBy(-1));
            web.addActionListener(e -> openInBrowser());
            bar.add(in); bar.add(out); bar.add(web);
            JPanel p = new JPanel(new BorderLayout());
            p.setOpaque(false);
            p.add(this, BorderLayout.CENTER);
            p.add(bar, BorderLayout.SOUTH);
            return p;
        }
    }

    static class MapDialog extends JDialog {
        private double[] result;

        private MapDialog(Component parent, String title, double[] initial, boolean pick) {
            super(owner(parent), title, ModalityType.APPLICATION_MODAL);
            MapPanel map = new MapPanel(pick);
            map.setPreferredSize(new Dimension(700, 460));
            if (initial != null) { map.setMark(initial[0], initial[1]); result = initial; }

            JLabel coord = new JLabel(initial == null ? "No location chosen yet" : fmt(initial));
            coord.setForeground(C.MUTED);

            JPanel head = new JPanel(new BorderLayout());
            head.setBackground(C.PRIMARY);
            head.setBorder(new EmptyBorder(10, 16, 10, 16));
            JLabel t = new JLabel(title);
            t.setForeground(Color.WHITE);
            t.setFont(t.getFont().deriveFont(Font.BOLD, 16f));
            head.add(t, BorderLayout.WEST);

            JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
            bottom.setBackground(Color.WHITE);
            bottom.add(coord);
            if (pick) {
                map.setOnPick(ll -> { result = ll; coord.setText(fmt(ll)); });
                Btn clear = new Btn("Clear", C.MUTED);
                clear.addActionListener(e -> { result = null; map.clearMark(); coord.setText("No location chosen yet"); });
                Btn ok = new Btn("Use this location", C.GREEN);
                ok.addActionListener(e -> {
                    if (result == null) JOptionPane.showMessageDialog(this, "Click on the map first.");
                    else dispose();
                });
                Btn cancel = new Btn("Cancel", C.RED);
                cancel.addActionListener(e -> { result = null; dispose(); });
                bottom.add(clear); bottom.add(ok); bottom.add(cancel);
            } else {
                Btn close = new Btn("Back", C.MUTED);
                close.addActionListener(e -> dispose());
                bottom.add(close);
            }
            setLayout(new BorderLayout());
            add(head, BorderLayout.NORTH);
            add(map.withControls(), BorderLayout.CENTER);
            add(bottom, BorderLayout.SOUTH);
            pack();
            setLocationRelativeTo(parent);
        }

        private static Window owner(Component c) {
            return c instanceof Window ? (Window) c : SwingUtilities.getWindowAncestor(c);
        }

        static String fmt(double[] c) { return String.format(Locale.ROOT, "Lat %.5f, Lng %.5f", c[0], c[1]); }

        /** Returns {lat,lng} or null if cancelled. */
        static double[] pick(Component parent, double[] initial) {
            MapDialog d = new MapDialog(parent, "Pick the house location", initial, true);
            d.setVisible(true);
            return d.result;
        }

        static void view(Component parent, String title, double[] c) {
            new MapDialog(parent, "Location - " + title, c, false).setVisible(true);
        }
    }

    // =====================================================================
    // LISTING DETAIL DIALOG (slideshow + reviews + map)
    // =====================================================================
    static class ListingDetailDialog extends JDialog {
        private int currentIndex = 0;
        private final List<byte[]> images = new ArrayList<>();
        private final List<String> captions = new ArrayList<>();
        private final JLabel photoLabel = new JLabel("", SwingConstants.CENTER);
        private final JLabel counter = new JLabel();
        private final JPanel thumbs = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));

        ListingDetailDialog(Frame owner, String title, String details,
                            List<byte[]> imgs, List<String> caps, List<Object[]> reviews, double[] coords) {
            super(owner, title, true);
            this.images.addAll(imgs);
            this.captions.addAll(caps);

            photoLabel.setPreferredSize(new Dimension(560, 360));
            photoLabel.setOpaque(true);
            photoLabel.setBackground(C.BG);

            JPanel top = new JPanel(new BorderLayout());
            top.setBackground(C.PRIMARY);
            top.setBorder(new EmptyBorder(12, 16, 12, 16));
            JLabel t = new JLabel(title);
            t.setForeground(Color.WHITE);
            t.setFont(t.getFont().deriveFont(Font.BOLD, 18f));
            top.add(t, BorderLayout.WEST);
            counter.setForeground(new Color(0xCCFBF1));
            top.add(counter, BorderLayout.EAST);

            JPanel nav = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 6));
            nav.setOpaque(false);
            Btn prev = new Btn("< Prev", C.BLUE);
            Btn next = new Btn("Next >", C.BLUE);
            Btn fullscreen = new Btn("View full size", C.ACCENT);
            Btn back = new Btn("Back", C.MUTED);
            prev.addActionListener(e -> shift(-1));
            next.addActionListener(e -> shift(1));
            fullscreen.addActionListener(e -> openFullscreen());
            back.addActionListener(e -> dispose());
            nav.add(prev); nav.add(next); nav.add(fullscreen); nav.add(back);

            thumbs.setOpaque(false);
            JScrollPane thumbScroll = new JScrollPane(thumbs);
            thumbScroll.setBorder(new LineBorder(C.BORDER, 1, true));
            thumbScroll.setPreferredSize(new Dimension(560, 92));
            thumbScroll.getViewport().setBackground(Color.WHITE);
            rebuildThumbs();

            JTextArea info = new JTextArea(details);
            info.setEditable(false);
            info.setLineWrap(true);
            info.setWrapStyleWord(true);
            info.setBackground(Color.WHITE);
            info.setBorder(new EmptyBorder(10, 12, 10, 12));

            JPanel infoPanel = new JPanel(new BorderLayout());
            infoPanel.setBackground(Color.WHITE);
            infoPanel.setBorder(new LineBorder(C.BORDER, 1, true));
            infoPanel.add(new JScrollPane(info), BorderLayout.CENTER);

            JPanel mapTab = new JPanel(new BorderLayout());
            mapTab.setBackground(Color.WHITE);
            if (coords == null) {
                JLabel none = new JLabel("The landlord has not set a map location for this house.", SwingConstants.CENTER);
                none.setForeground(C.MUTED);
                mapTab.add(none, BorderLayout.CENTER);
            } else {
                MapPanel map = new MapPanel(false);
                map.setMark(coords[0], coords[1]);
                mapTab.add(map.withControls(), BorderLayout.CENTER);
            }

            JTabbedPane tabs = new JTabbedPane();
            tabs.addTab("Details", infoPanel);
            tabs.addTab("Reviews (" + (reviews == null ? 0 : reviews.size()) + ")", buildReviews(reviews));
            tabs.addTab("Map", mapTab);
            tabs.setPreferredSize(new Dimension(560, 300));

            JPanel center = new JPanel(new BorderLayout(0, 6));
            center.setBackground(Color.WHITE);
            center.setBorder(new EmptyBorder(10, 10, 10, 10));
            center.add(photoLabel, BorderLayout.NORTH);
            center.add(nav, BorderLayout.CENTER);

            JPanel south = new JPanel(new BorderLayout(0, 6));
            south.setOpaque(false);
            south.setBorder(new EmptyBorder(0, 10, 10, 10));
            south.add(thumbScroll, BorderLayout.NORTH);
            south.add(tabs, BorderLayout.CENTER);

            JPanel body = new JPanel(new BorderLayout());
            body.setBackground(Color.WHITE);
            body.add(center, BorderLayout.CENTER);
            body.add(south, BorderLayout.SOUTH);

            JScrollPane bodyScroll = new JScrollPane(body);
            bodyScroll.setBorder(null);
            bodyScroll.getVerticalScrollBar().setUnitIncrement(16);

            setLayout(new BorderLayout());
            add(top, BorderLayout.NORTH);
            add(bodyScroll, BorderLayout.CENTER);
            int screenH = Toolkit.getDefaultToolkit().getScreenSize().height;
            setSize(680, Math.min(900, screenH - 80));
            setLocationRelativeTo(owner);
            showCurrent();
        }

        private JPanel buildReviews(List<Object[]> reviews) {
            JPanel wrap = new JPanel();
            wrap.setBackground(Color.WHITE);
            wrap.setLayout(new BoxLayout(wrap, BoxLayout.Y_AXIS));
            wrap.setBorder(new EmptyBorder(8, 12, 8, 12));
            if (reviews == null || reviews.isEmpty()) {
                JLabel empty = new JLabel("No reviews yet.");
                empty.setForeground(C.MUTED);
                wrap.add(empty);
            } else {
                SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy");
                for (Object[] r : reviews) {
                    String stars = "*".repeat(((Number) r[1]).intValue());
                    JLabel head = new JLabel(stars + "  " + r[0] + " - " + fmt.format((java.util.Date) r[3]));
                    head.setForeground(C.STAR);
                    head.setFont(head.getFont().deriveFont(Font.BOLD));
                    JTextArea body = new JTextArea(Ui.s(r[2]));
                    body.setEditable(false);
                    body.setLineWrap(true);
                    body.setWrapStyleWord(true);
                    body.setBackground(Color.WHITE);
                    JPanel card = new JPanel(new BorderLayout(0, 2));
                    card.setBackground(Color.WHITE);
                    card.setBorder(BorderFactory.createCompoundBorder(
                            new LineBorder(C.BORDER, 1, true), new EmptyBorder(6, 8, 6, 8)));
                    card.add(head, BorderLayout.NORTH);
                    card.add(body, BorderLayout.CENTER);
                    card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 90));
                    wrap.add(card);
                    wrap.add(Box.createVerticalStrut(6));
                }
            }
            JScrollPane sp = new JScrollPane(wrap);
            sp.setBorder(null);
            JPanel p = new JPanel(new BorderLayout());
            p.add(sp, BorderLayout.CENTER);
            return p;
        }

        private void rebuildThumbs() {
            thumbs.removeAll();
            for (int i = 0; i < images.size(); i++) {
                final int idx = i;
                try {
                    BufferedImage b = ImageIO.read(new ByteArrayInputStream(images.get(i)));
                    double s = Math.min(70.0 / b.getWidth(), 60.0 / b.getHeight());
                    ImageIcon ic = new ImageIcon(b.getScaledInstance(
                            (int) (b.getWidth() * s), (int) (b.getHeight() * s), Image.SCALE_SMOOTH));
                    JLabel l = new JLabel(ic);
                    l.setBorder(i == currentIndex
                            ? new LineBorder(C.ACCENT, 3, true)
                            : new LineBorder(C.BORDER, 1, true));
                    l.setCursor(new Cursor(Cursor.HAND_CURSOR));
                    l.addMouseListener(new MouseAdapter() {
                        @Override public void mouseClicked(MouseEvent e) {
                            currentIndex = idx; showCurrent(); rebuildThumbs();
                        }
                    });
                    thumbs.add(l);
                } catch (Exception ignored) {}
            }
            thumbs.revalidate();
            thumbs.repaint();
        }

        private void shift(int d) {
            if (images.isEmpty()) return;
            currentIndex = (currentIndex + d + images.size()) % images.size();
            showCurrent();
            rebuildThumbs();
        }

        private void showCurrent() {
            if (images.isEmpty()) {
                photoLabel.setIcon(null);
                photoLabel.setText("No photos for this listing");
                counter.setText("0 / 0");
                return;
            }
            try {
                BufferedImage b = ImageIO.read(new ByteArrayInputStream(images.get(currentIndex)));
                double s = Math.min(540.0 / b.getWidth(), 340.0 / b.getHeight());
                photoLabel.setText(null);
                photoLabel.setIcon(new ImageIcon(b.getScaledInstance(
                        (int) (b.getWidth() * s), (int) (b.getHeight() * s), Image.SCALE_SMOOTH)));
            } catch (Exception e) {
                photoLabel.setIcon(null);
                photoLabel.setText("Cannot display photo");
            }
            String cap = currentIndex < captions.size() ? captions.get(currentIndex) : "";
            counter.setText((currentIndex + 1) + " / " + images.size()
                    + (cap.isEmpty() ? "" : "  -  " + cap));
        }

        private void openFullscreen() {
            if (images.isEmpty()) return;
            JFrame f = new JFrame("Photo " + (currentIndex + 1));
            try {
                BufferedImage b = ImageIO.read(new ByteArrayInputStream(images.get(currentIndex)));
                JLabel l = new JLabel(new ImageIcon(b));
                f.add(new JScrollPane(l));
            } catch (Exception ignored) {}
            f.setSize(1000, 750);
            f.setLocationRelativeTo(this);
            f.setVisible(true);
        }
    }

    // =====================================================================
    // SWING HELPERS
    // =====================================================================
    static class Ui {
        interface Task { void run() throws Exception; }

        static void run(Component parent, Task t) {
            try { t.run(); }
            catch (Exception e) {
                String m = e.getMessage();
                if (e instanceof SQLException) m = "Database error: " + m
                        + "\nIs XAMPP MySQL running with the updated schema (schema.sql)?";
                JOptionPane.showMessageDialog(parent, m, "Error", JOptionPane.ERROR_MESSAGE);
            }
        }

        static String s(Object o) { return o == null ? "" : o.toString(); }

        static String html(String text) {
            String esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>");
            int w = Math.min(280, Math.max(30, text.length() * 9));
            return "<html><body style='width:" + w + "px'>" + esc + "</body></html>";
        }

        static JLabel lbl(String text) {
            JLabel l = new JLabel(text);
            l.setForeground(C.MUTED);
            l.setFont(l.getFont().deriveFont(Font.BOLD, 12f));
            return l;
        }

        static JTextField field(int cols) {
            JTextField f = new JTextField(cols);
            styleField(f);
            return f;
        }

        static void styleField(JTextField f) {
            f.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(C.BORDER, 1, true), new EmptyBorder(6, 8, 6, 8)));
        }

        static JPanel row(Component... comps) {
            JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
            p.setOpaque(false);
            for (Component c : comps) p.add(c);
            return p;
        }

        static JPanel card() {
            JPanel p = new JPanel();
            p.setBackground(Color.WHITE);
            p.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(C.BORDER, 1, true), new EmptyBorder(6, 10, 6, 10)));
            return p;
        }

        /** A panel that scrolls vertically when the window is small and stretches when it is big. */
        static class ScrollPage extends JPanel implements Scrollable {
            ScrollPage(JComponent content) {
                super(new BorderLayout());
                setOpaque(false);
                add(content, BorderLayout.CENTER);
            }
            public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
            public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
            public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return 100; }
            public boolean getScrollableTracksViewportWidth() { return true; }
            public boolean getScrollableTracksViewportHeight() {
                return getParent() instanceof JViewport vp && vp.getHeight() > getPreferredSize().height;
            }
        }

        static JScrollPane page(JComponent content) {
            JScrollPane sp = new JScrollPane(new ScrollPage(content));
            sp.setBorder(null);
            sp.getVerticalScrollBar().setUnitIncrement(16);
            sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            sp.getViewport().setBackground(C.BG);
            return sp;
        }

        static boolean confirm(Component parent, String msg, String title) {
            return JOptionPane.showConfirmDialog(parent, msg, title,
                    JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.YES_OPTION;
        }

        /** Ask before closing a dashboard window with the X button. */
        static void guardClose(JFrame f) {
            f.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            f.addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent e) {
                    if (confirm(f, "Do you want to exit the application?", "Exit")) System.exit(0);
                }
            });
        }

        static void showListing(Frame owner, int id, String title, String details) throws Exception {
            new ListingDetailDialog(owner, title, details, Dao.listingPhotos(id), Dao.listingCaptions(id),
                    Dao.listingReviews(id), Dao.coords(id)).setVisible(true);
        }

        static void showMap(Component parent, int id, String title) throws Exception {
            double[] c = Dao.coords(id);
            if (c == null) {
                JOptionPane.showMessageDialog(parent, "The landlord has not set a map location for this house yet.");
                return;
            }
            MapDialog.view(parent, title, c);
        }

        static void changePassword(Component parent, User me) {
            JPasswordField o = new JPasswordField(14), n = new JPasswordField(14), c = new JPasswordField(14);
            JPanel p = new JPanel(new GridLayout(0, 1, 0, 4));
            p.add(new JLabel("Current password")); p.add(o);
            p.add(new JLabel("New password (min 6 characters)")); p.add(n);
            p.add(new JLabel("Repeat new password")); p.add(c);
            if (JOptionPane.showConfirmDialog(parent, p, "Change password",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
            run(parent, () -> {
                String np = new String(n.getPassword());
                if (!np.equals(new String(c.getPassword()))) throw new Exception("New passwords do not match.");
                Dao.changePassword(me.id(), new String(o.getPassword()), np);
                JOptionPane.showMessageDialog(parent, "Password changed.");
            });
        }

        static JPanel header(JFrame f, String title, User u) {
            JPanel p = new JPanel(new BorderLayout());
            p.setBackground(C.PRIMARY);
            p.setBorder(new EmptyBorder(12, 20, 12, 20));
            JLabel t = new JLabel(title);
            t.setForeground(Color.WHITE);
            t.setFont(t.getFont().deriveFont(Font.BOLD, 22f));
            JLabel w = new JLabel("Signed in as " + u.name());
            w.setForeground(new Color(0xCCFBF1));
            Btn bell = new Btn("Notifications", C.BLUE);
            new Notifier(f, u, bell);
            Btn pw = new Btn("Password", C.PRIMARY_D);
            pw.addActionListener(e -> changePassword(f, u));
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
            right.setOpaque(false);
            right.add(w);
            right.add(bell);
            right.add(pw);
            right.add(logoutButton(f));
            p.add(t, BorderLayout.WEST);
            p.add(right, BorderLayout.EAST);
            return p;
        }

        static JTabbedPane tabs() {
            JTabbedPane t = new JTabbedPane();
            t.setBackground(C.BG);
            t.setFont(t.getFont().deriveFont(Font.BOLD, 14f));
            return t;
        }

        static DefaultTableModel model(String... cols) {
            return new DefaultTableModel(cols, 0) {
                @Override public boolean isCellEditable(int r, int c) { return false; }
            };
        }

        static JTable grid(DefaultTableModel m) {
            JTable t = new JTable(m);
            t.setRowHeight(30);
            t.setShowGrid(false);
            t.setIntercellSpacing(new Dimension(0, 0));
            t.setFillsViewportHeight(true);
            t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            t.removeColumn(t.getColumnModel().getColumn(0));
            JTableHeader h = t.getTableHeader();
            h.setReorderingAllowed(false);
            h.setPreferredSize(new Dimension(0, 36));
            h.setDefaultRenderer(new DefaultTableCellRenderer() {
                @Override public Component getTableCellRendererComponent(JTable tb, Object v, boolean sel,
                                                                         boolean foc, int r, int c) {
                    JLabel l = (JLabel) super.getTableCellRendererComponent(tb, v, false, false, r, c);
                    l.setOpaque(true);
                    l.setBackground(C.DARK);
                    l.setForeground(Color.WHITE);
                    l.setFont(l.getFont().deriveFont(Font.BOLD));
                    l.setBorder(new EmptyBorder(0, 8, 0, 8));
                    return l;
                }
            });
            t.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
                @Override public Component getTableCellRendererComponent(JTable tb, Object v, boolean sel,
                                                                         boolean foc, int r, int c) {
                    JLabel l = (JLabel) super.getTableCellRendererComponent(tb, v, sel, false, r, c);
                    l.setBorder(new EmptyBorder(0, 8, 0, 8));
                    l.setBackground(sel ? C.SELECT : (r % 2 == 0 ? Color.WHITE : C.ROW_ALT));
                    l.setForeground(C.TEXT);
                    String s = v == null ? "" : v.toString();
                    if (s.equals("ACCEPTED") || s.equals("Yes") || s.equals("ACTION_TAKEN")) {
                        l.setForeground(C.GREEN); l.setFont(l.getFont().deriveFont(Font.BOLD));
                    } else if (s.equals("REJECTED") || s.equals("No") || s.equals("OPEN")) {
                        l.setForeground(C.RED); l.setFont(l.getFont().deriveFont(Font.BOLD));
                    } else if (s.equals("PENDING") || s.equals("NEW")) {
                        l.setForeground(new Color(0xB45309)); l.setFont(l.getFont().deriveFont(Font.BOLD));
                    } else if (s.equals("DISMISSED")) {
                        l.setForeground(C.MUTED); l.setFont(l.getFont().deriveFont(Font.BOLD));
                    }
                    return l;
                }
            });
            return t;
        }

        static JScrollPane scroll(JTable t) {
            JScrollPane sp = new JScrollPane(t);
            sp.setBorder(new LineBorder(C.BORDER, 1, true));
            sp.getViewport().setBackground(Color.WHITE);
            return sp;
        }

        static void fill(DefaultTableModel m, List<Object[]> rows) {
            m.setRowCount(0);
            rows.forEach(m::addRow);
        }

        static int selectedModelRow(JTable t) {
            int r = t.getSelectedRow();
            return r < 0 ? -1 : t.convertRowIndexToModel(r);
        }

        static int selectedId(Component parent, JTable t) {
            int mr = selectedModelRow(t);
            if (mr < 0) { JOptionPane.showMessageDialog(parent, "Select a row first."); return -1; }
            return ((Number) t.getModel().getValueAt(mr, 0)).intValue();
        }

        static JButton logoutButton(JFrame f) {
            JButton b = new Btn("Log out", C.ACCENT);
            b.addActionListener(e -> {
                if (confirm(f, "Do you want to log out?", "Log out")) {
                    f.dispose();
                    new LoginFrame().setVisible(true);
                }
            });
            return b;
        }
    }

    // =====================================================================
    // NOTIFICATIONS (bell button + pop-up toast + notification centre)
    // =====================================================================
    static class Toast {
        static void show(JFrame owner, String text) {
            Toolkit.getDefaultToolkit().beep();
            JWindow w = new JWindow(owner);
            JPanel p = new JPanel(new BorderLayout(0, 4));
            p.setBackground(C.DARK);
            p.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(C.ACCENT, 2, true), new EmptyBorder(10, 14, 10, 14)));
            JLabel head = new JLabel("New notification");
            head.setForeground(C.ACCENT_L);
            head.setFont(head.getFont().deriveFont(Font.BOLD, 12f));
            JLabel msg = new JLabel(Ui.html(text));
            msg.setForeground(Color.WHITE);
            p.add(head, BorderLayout.NORTH);
            p.add(msg, BorderLayout.CENTER);
            w.setContentPane(p);
            w.pack();
            Rectangle b = owner.getGraphicsConfiguration().getBounds();
            w.setLocation(b.x + b.width - w.getWidth() - 24, b.y + b.height - w.getHeight() - 60);
            w.setAlwaysOnTop(true);
            p.setCursor(new Cursor(Cursor.HAND_CURSOR));
            p.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { w.dispose(); }
            });
            w.setVisible(true);
            javax.swing.Timer tm = new javax.swing.Timer(5000, e -> w.dispose());
            tm.setRepeats(false);
            tm.start();
        }
    }

    static class Notifier {
        private final JFrame frame;
        private final User me;
        private final Btn bell;
        private final javax.swing.Timer timer;
        private long last = -1;
        private boolean busy;

        Notifier(JFrame frame, User me, Btn bell) {
            this.frame = frame;
            this.me = me;
            this.bell = bell;
            bell.addActionListener(e -> {
                new NotificationsDialog(frame, me).setVisible(true);
                poll();
            });
            timer = new javax.swing.Timer(4000, e -> poll());
            frame.addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent e) { timer.stop(); }
            });
            poll();
            timer.start();
        }

        private void update(long count) {
            bell.setText(count > 0 ? "Notifications (" + count + ")" : "Notifications");
            bell.setBase(count > 0 ? C.RED : C.BLUE);
        }

        void poll() {
            if (busy) return;
            busy = true;
            new SwingWorker<Object[], Void>() {
                @Override protected Object[] doInBackground() throws Exception {
                    long c = Dao.unread(me.id());
                    String latest = null;
                    if (c > 0) {
                        List<Object[]> r = Dao.latestUnread(me.id());
                        if (!r.isEmpty()) latest = Ui.s(r.get(0)[0]);
                    }
                    return new Object[]{c, latest};
                }
                @Override protected void done() {
                    busy = false;
                    try {
                        Object[] r = get();
                        long c = (Long) r[0];
                        update(c);
                        if (last >= 0 && c > last && r[1] != null) Toast.show(frame, (String) r[1]);
                        last = c;
                    } catch (Exception ignored) {}
                }
            }.execute();
        }
    }

    static class NotificationsDialog extends JDialog {
        NotificationsDialog(JFrame owner, User me) {
            super(owner, "Notifications", true);
            DefaultTableModel m = Ui.model("ID", "Notification", "", "Time");
            JTable t = Ui.grid(m);
            t.getColumnModel().getColumn(0).setPreferredWidth(430);
            t.getColumnModel().getColumn(1).setPreferredWidth(50);
            t.getColumnModel().getColumn(2).setPreferredWidth(150);
            try {
                Ui.fill(m, Dao.notifications(me.id()));
                Dao.markAllRead(me.id());
            } catch (Exception e) {
                JOptionPane.showMessageDialog(owner, "Could not load notifications: " + e.getMessage());
            }

            JPanel head = new JPanel(new BorderLayout());
            head.setBackground(C.PRIMARY);
            head.setBorder(new EmptyBorder(12, 16, 12, 16));
            JLabel h = new JLabel("Notifications");
            h.setForeground(Color.WHITE);
            h.setFont(h.getFont().deriveFont(Font.BOLD, 18f));
            head.add(h, BorderLayout.WEST);

            Btn clear = new Btn("Clear all", C.RED);
            clear.addActionListener(e -> Ui.run(this, () -> { Dao.clearNotifications(me.id()); m.setRowCount(0); }));
            Btn close = new Btn("Back", C.MUTED);
            close.addActionListener(e -> dispose());
            JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
            bottom.setBackground(Color.WHITE);
            bottom.add(clear);
            bottom.add(close);

            JPanel mid = new JPanel(new BorderLayout());
            mid.setBorder(new EmptyBorder(10, 10, 10, 10));
            mid.setBackground(C.BG);
            mid.add(Ui.scroll(t));

            setLayout(new BorderLayout());
            add(head, BorderLayout.NORTH);
            add(mid, BorderLayout.CENTER);
            add(bottom, BorderLayout.SOUTH);
            setSize(720, 460);
            setLocationRelativeTo(owner);
        }
    }

    // =====================================================================
    // CHAT DIALOG (edit / delete own messages)
    // =====================================================================
    static class ChatDialog extends JDialog {
        private final User me;
        private final int inquiryId;
        private final JPanel list = new JPanel();
        private final JScrollPane sp;
        private final JTextField input = new JTextField();
        private final Btn send = new Btn("Send", C.PRIMARY);
        private final Btn cancelEdit = new Btn("Cancel", C.MUTED);
        private final JLabel editBanner = new JLabel("Editing message - press Save to update it");
        private final javax.swing.Timer timer;
        private String lastSig = "";
        private int editingId = -1;

        ChatDialog(Frame owner, User me, int inquiryId, String topic) {
            super(owner, "Discussion - " + topic, false);
            this.me = me;
            this.inquiryId = inquiryId;

            list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
            list.setBackground(C.CHAT_BG);
            list.setBorder(new EmptyBorder(10, 12, 10, 12));
            JPanel wrap = new JPanel(new BorderLayout());
            wrap.setBackground(C.CHAT_BG);
            wrap.add(list, BorderLayout.NORTH);
            sp = new JScrollPane(wrap);
            sp.setBorder(null);
            sp.getVerticalScrollBar().setUnitIncrement(16);
            sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

            JPanel head = new JPanel(new BorderLayout(10, 0));
            head.setBackground(C.PRIMARY);
            head.setBorder(new EmptyBorder(10, 16, 10, 16));
            Btn back = new Btn("< Back", C.PRIMARY_D);
            back.addActionListener(e -> dispose());
            JLabel t = new JLabel(topic);
            t.setForeground(Color.WHITE);
            t.setFont(t.getFont().deriveFont(Font.BOLD, 16f));
            Btn refresh = new Btn("Refresh", C.ACCENT);
            refresh.addActionListener(e -> { lastSig = ""; load(false); });
            head.add(back, BorderLayout.WEST);
            head.add(t, BorderLayout.CENTER);
            head.add(refresh, BorderLayout.EAST);

            Ui.styleField(input);
            send.addActionListener(e -> send());
            input.addActionListener(e -> send());
            cancelEdit.addActionListener(e -> stopEditing());
            cancelEdit.setVisible(false);
            editBanner.setForeground(C.ACCENT);
            editBanner.setFont(editBanner.getFont().deriveFont(Font.BOLD, 12f));
            editBanner.setVisible(false);

            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            buttons.setOpaque(false);
            buttons.add(cancelEdit);
            buttons.add(send);

            JPanel bottom = new JPanel(new BorderLayout(8, 4));
            bottom.setBackground(Color.WHITE);
            bottom.setBorder(new EmptyBorder(10, 12, 10, 12));
            bottom.add(editBanner, BorderLayout.NORTH);
            bottom.add(input, BorderLayout.CENTER);
            bottom.add(buttons, BorderLayout.EAST);

            setLayout(new BorderLayout());
            add(head, BorderLayout.NORTH);
            add(sp, BorderLayout.CENTER);
            add(bottom, BorderLayout.SOUTH);
            setSize(540, 640);
            setLocationRelativeTo(owner);
            setDefaultCloseOperation(DISPOSE_ON_CLOSE);

            timer = new javax.swing.Timer(3000, e -> load(true));
            addWindowListener(new WindowAdapter() {
                @Override public void windowClosed(WindowEvent e) { timer.stop(); }
            });
            load(false);
            timer.start();
        }

        private JButton link(String text, Color col) {
            JButton b = new JButton(text);
            b.setForeground(col);
            b.setFont(b.getFont().deriveFont(Font.BOLD, 11f));
            b.setBorderPainted(false);
            b.setContentAreaFilled(false);
            b.setFocusPainted(false);
            b.setMargin(new Insets(0, 4, 0, 4));
            b.setCursor(new Cursor(Cursor.HAND_CURSOR));
            return b;
        }

        private void startEditing(int id, String body) {
            editingId = id;
            input.setText(body);
            input.requestFocus();
            send.setText("Save");
            cancelEdit.setVisible(true);
            editBanner.setVisible(true);
            revalidate();
        }

        private void stopEditing() {
            editingId = -1;
            input.setText("");
            send.setText("Send");
            cancelEdit.setVisible(false);
            editBanner.setVisible(false);
            revalidate();
        }

        private void load(boolean quiet) {
            try {
                List<Object[]> msgs = Dao.messages(inquiryId, me.id());
                StringBuilder sb = new StringBuilder();
                for (Object[] m : msgs) sb.append(m[0]).append(':').append(Ui.s(m[3]).hashCode()).append(';');
                String sig = sb.toString();
                if (sig.equals(lastSig)) return;
                lastSig = sig;

                list.removeAll();
                if (msgs.isEmpty()) {
                    JLabel hint = new JLabel("No messages yet - say hello!");
                    hint.setForeground(C.MUTED);
                    list.add(hint);
                }
                SimpleDateFormat fmt = new SimpleDateFormat("dd MMM, HH:mm");
                for (Object[] m : msgs) {
                    final int msgId = ((Number) m[0]).intValue();
                    final String body = (String) m[3];
                    boolean mine = ((Number) m[2]).intValue() == me.id();
                    boolean edited = m[5] != null && ((Number) m[5]).intValue() == 1;
                    String who = mine ? "You" : (String) m[1];

                    JLabel meta = new JLabel(who + "  -  " + fmt.format((java.util.Date) m[4])
                            + (edited ? "  (edited)" : ""));
                    meta.setFont(meta.getFont().deriveFont(11f));
                    meta.setForeground(C.MUTED);

                    JPanel metaRow = new JPanel(new FlowLayout(mine ? FlowLayout.RIGHT : FlowLayout.LEFT, 2, 0));
                    metaRow.setOpaque(false);
                    if (mine) {
                        JButton edit = link("Edit", C.BLUE);
                        edit.addActionListener(e -> startEditing(msgId, body));
                        JButton del = link("Delete", C.RED);
                        del.addActionListener(e -> {
                            if (Ui.confirm(this, "Delete this message?", "Delete message"))
                                Ui.run(this, () -> {
                                    Dao.deleteMessage(msgId, me.id());
                                    if (editingId == msgId) stopEditing();
                                    lastSig = "";
                                    load(false);
                                });
                        });
                        metaRow.add(edit);
                        metaRow.add(del);
                    }
                    metaRow.add(meta);

                    Bubble b = new Bubble(Ui.html(body), mine ? C.PRIMARY : Color.WHITE,
                            mine ? Color.WHITE : C.TEXT);
                    float align = mine ? Component.RIGHT_ALIGNMENT : Component.LEFT_ALIGNMENT;
                    metaRow.setAlignmentX(align);
                    b.setAlignmentX(align);

                    JPanel col = new JPanel();
                    col.setOpaque(false);
                    col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
                    col.add(metaRow);
                    col.add(b);
                    JPanel row = new JPanel(new FlowLayout(mine ? FlowLayout.RIGHT : FlowLayout.LEFT, 0, 4));
                    row.setOpaque(false);
                    row.add(col);
                    row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
                    row.setAlignmentX(Component.LEFT_ALIGNMENT);
                    list.add(row);
                }
                list.revalidate();
                list.repaint();
                SwingUtilities.invokeLater(() -> {
                    JScrollBar bar = sp.getVerticalScrollBar();
                    bar.setValue(bar.getMaximum());
                });
            } catch (Exception e) {
                if (!quiet) JOptionPane.showMessageDialog(this, "Could not load messages: " + e.getMessage());
            }
        }

        private void send() {
            String text = input.getText().trim();
            if (text.isEmpty()) return;
            Ui.run(this, () -> {
                if (editingId > 0) {
                    Dao.editMessage(editingId, me.id(), text);
                    stopEditing();
                } else {
                    Dao.sendMessage(inquiryId, me.id(), text);
                    input.setText("");
                }
                lastSig = "";
                load(false);
            });
        }
    }

    // =====================================================================
    // LOGIN / REGISTER
    // =====================================================================
    static class LoginFrame extends JFrame {
        private final JTextField loginEmail = new JTextField();
        private final JPasswordField loginPass = new JPasswordField();
        private final JTextField regName = new JTextField(), regEmail = new JTextField(), regPhone = new JTextField();
        private final JPasswordField regPass = new JPasswordField();
        private final JComboBox<String> regRole = new JComboBox<>(new String[]{"STUDENT", "LANDLORD"});
        private final JTabbedPane tabs = Ui.tabs();

        LoginFrame() {
            super("INES Housing Connect ");
            for (JTextField f : new JTextField[]{loginEmail, loginPass, regName, regEmail, regPhone, regPass})
                Ui.styleField(f);

            JPanel brand = new JPanel();
            brand.setBackground(C.PRIMARY);
            brand.setLayout(new BoxLayout(brand, BoxLayout.Y_AXIS));
            brand.setBorder(new EmptyBorder(60, 32, 30, 32));
            brand.setPreferredSize(new Dimension(310, 100));
            JLabel a = new JLabel("INES");
            a.setForeground(new Color(0xFCD34D));
            a.setFont(a.getFont().deriveFont(Font.BOLD, 44f));
            JLabel b = new JLabel("Housing Connect");
            b.setForeground(Color.WHITE);
            b.setFont(b.getFont().deriveFont(Font.BOLD, 26f));
            JLabel c = new JLabel("<html>Find a safe room near campus,<br>talk to landlords directly,<br>and move in with confidence.</html>");
            c.setForeground(new Color(0xCCFBF1));
            c.setFont(c.getFont().deriveFont(15f));
            brand.add(a); brand.add(b);
            brand.add(Box.createVerticalStrut(24));
            brand.add(c);
            brand.add(Box.createVerticalGlue());
            JLabel foot = new JLabel("INES-Ruhengeri students only");
            foot.setForeground(new Color(0x99F6E4));
            brand.add(foot);

            tabs.setBackground(Color.WHITE);
            tabs.add("Login", loginPanel());
            tabs.add("Register", registerPanel());
            JPanel right = new JPanel(new BorderLayout());
            right.setBackground(Color.WHITE);
            right.setBorder(new EmptyBorder(20, 16, 16, 16));
            right.add(tabs);

            setLayout(new BorderLayout());
            add(brand, BorderLayout.WEST);
            add(right, BorderLayout.CENTER);
            setSize(820, 560);
            setLocationRelativeTo(null);
            setDefaultCloseOperation(EXIT_ON_CLOSE);
        }

        private void enter(User u) {
            dispose();
            switch (u.role()) {
                case "ADMIN" -> new AdminFrame(u).setVisible(true);
                case "LANDLORD" -> new LandlordFrame(u).setVisible(true);
                default -> new StudentFrame(u).setVisible(true);
            }
        }

        private JPanel form(String[] labels, JComponent[] fields, JButton action) {
            JPanel grid = new JPanel(new GridLayout(labels.length * 2, 1, 0, 2));
            grid.setOpaque(false);
            for (int i = 0; i < labels.length; i++) { grid.add(Ui.lbl(labels[i])); grid.add(fields[i]); }
            JPanel p = new JPanel(new BorderLayout(0, 16));
            p.setBackground(Color.WHITE);
            p.setBorder(new EmptyBorder(20, 24, 20, 24));
            p.add(grid, BorderLayout.CENTER);
            p.add(action, BorderLayout.SOUTH);
            return p;
        }

        private JPanel loginPanel() {
            JButton b = new Btn("Log in", C.PRIMARY);
            b.addActionListener(e -> Ui.run(this, () -> {
                User u = Dao.login(loginEmail.getText(), new String(loginPass.getPassword()));
                if (u == null) throw new Exception("Wrong email or password.");
                enter(u);
            }));
            getRootPane().setDefaultButton(b);

            JCheckBox show = new JCheckBox("Show password");
            show.setOpaque(false);
            char echo = loginPass.getEchoChar();
            show.addActionListener(e -> loginPass.setEchoChar(show.isSelected() ? (char) 0 : echo));

            JPanel p = form(new String[]{"EMAIL", "PASSWORD"}, new JComponent[]{loginEmail, loginPass}, b);
            p.add(show, BorderLayout.NORTH);
            return p;
        }

        private JPanel registerPanel() {
            JButton b = new Btn("Create account", C.PRIMARY);
            b.addActionListener(e -> Ui.run(this, () -> {
                String email = regEmail.getText();
                String pw = new String(regPass.getPassword());
                Dao.register(regName.getText(), email, regPhone.getText(), pw,
                        (String) regRole.getSelectedItem());
                regName.setText(""); regEmail.setText(""); regPhone.setText(""); regPass.setText("");

                if (Ui.confirm(this, "Account created successfully.\nDo you want to log in now?",
                        "Registration complete")) {
                    User u = Dao.login(email, pw);
                    if (u != null) { enter(u); return; }
                }
                loginEmail.setText(email.trim().toLowerCase());
                loginPass.setText("");
                tabs.setSelectedIndex(0);
                loginPass.requestFocus();
            }));
            JScrollPane sc = new JScrollPane(form(
                    new String[]{"FULL NAME", "EMAIL (STUDENTS: INES EMAIL)", "PHONE", "PASSWORD", "I AM A"},
                    new JComponent[]{regName, regEmail, regPhone, regPass, regRole}, b));
            sc.setBorder(null);
            sc.getVerticalScrollBar().setUnitIncrement(16);
            JPanel wrap = new JPanel(new BorderLayout());
            wrap.add(sc);
            return wrap;
        }
    }

    // =====================================================================
    // LANDLORD DASHBOARD
    // =====================================================================
    static class LandlordFrame extends JFrame {
        private final User me;
        private final DefaultTableModel lm = Ui.model("ID", "Title", "Location", "Rent (RWF)", "Type",
                "Available", "Photos", "Description", "Map");
        private final DefaultTableModel im = Ui.model("ID", "Listing", "Student", "Phone", "Message", "Status", "Date");
        private final JTable lt = Ui.grid(lm), it = Ui.grid(im);
        private final PhotoPanel photos = new PhotoPanel();

        LandlordFrame(User u) {
            super("Landlord dashboard - " + u.name());
            this.me = u;
            String status = "";
            try { status = Dao.isVerified(u.id()) ? "  (Verified)" : "  (Pending verification)"; }
            catch (SQLException ignored) {}
            JTabbedPane tabs = Ui.tabs();
            tabs.add("My Listings", listingsPanel());
            tabs.add("Student Inquiries & Discussion", inquiriesPanel());
            setLayout(new BorderLayout());
            add(Ui.header(this, "Landlord Dashboard" + status, u), BorderLayout.NORTH);
            add(tabs, BorderLayout.CENTER);
            setSize(1180, 780);
            setLocationRelativeTo(null);
            Ui.guardClose(this);
            lt.getSelectionModel().addListSelectionListener(e -> {
                if (!e.getValueIsAdjusting()) showSelected();
            });
            refresh();
        }

        private void refresh() {
            Ui.run(this, () -> {
                Ui.fill(lm, Dao.myListings(me.id()));
                Ui.fill(im, Dao.landlordInquiries(me.id()));
                photos.display(null, "Select a listing to see its photo and details.", 0);
            });
        }

        private String detailsOf(int mr) {
            return Ui.s(lm.getValueAt(mr, 1)) + "\n" + Ui.s(lm.getValueAt(mr, 2)) + "  -  "
                    + Ui.s(lm.getValueAt(mr, 3)) + " RWF / month\n" + Ui.s(lm.getValueAt(mr, 4))
                    + "\n\n" + Ui.s(lm.getValueAt(mr, 7));
        }

        private void showSelected() {
            int mr = Ui.selectedModelRow(lt);
            if (mr < 0) return;
            int id = ((Number) lm.getValueAt(mr, 0)).intValue();
            String d = detailsOf(mr);
            int count = 0;
            try { count = Dao.photoCount(id); } catch (SQLException ignored) {}
            try { photos.display(Dao.photo(id), d, count); }
            catch (SQLException ex) { photos.display(null, d, count); }
        }

        private JFileChooser imageChooser() {
            JFileChooser fc = new JFileChooser();
            fc.setFileFilter(new FileNameExtensionFilter("Images (JPG, PNG, GIF)", "jpg", "jpeg", "png", "gif"));
            return fc;
        }

        private JComponent listingsPanel() {
            JTextField title = Ui.field(12), loc = Ui.field(12), price = Ui.field(7), desc = Ui.field(28);
            JTextField amenities = Ui.field(24), contactHours = Ui.field(10);
            JSpinner bedrooms = new JSpinner(new SpinnerNumberModel(1, 0, 20, 1));
            JSpinner bathrooms = new JSpinner(new SpinnerNumberModel(1, 0, 20, 1));
            JComboBox<String> type = new JComboBox<>(new String[]{
                    "Single room", "Shared room", "Self-contained", "Apartment", "Hostel", "Studio"});
            JSpinner availableFrom = new JSpinner(new SpinnerDateModel());
            availableFrom.setEditor(new JSpinner.DateEditor(availableFrom, "yyyy-MM-dd"));

            PhotoGallery gallery = new PhotoGallery();

            // map location chosen for the new listing
            final double[][] picked = {null};
            JLabel pickedLbl = new JLabel("Not set (students will not see a map)");
            pickedLbl.setForeground(C.MUTED);
            Btn pickBtn = new Btn("Pick house on map", C.BLUE);
            pickBtn.addActionListener(e -> {
                double[] r = MapDialog.pick(this, picked[0]);
                if (r != null) { picked[0] = r; pickedLbl.setText(MapDialog.fmt(r)); pickedLbl.setForeground(C.GREEN); }
            });

            Btn add = new Btn("Publish listing", C.PRIMARY);
            add.addActionListener(e -> Ui.run(this, () -> {
                int rent;
                try { rent = Integer.parseInt(price.getText().trim()); }
                catch (NumberFormatException x) { throw new Exception("Rent must be a number (RWF)."); }
                if (gallery.getEntries().isEmpty())
                    throw new Exception("Please add at least one photo of the house.");

                List<byte[]> phs = new ArrayList<>();
                List<String> caps = new ArrayList<>();
                for (PhotoGallery.PhotoEntry pe : gallery.getEntries()) {
                    phs.add(pe.data);
                    caps.add(pe.caption == null ? "" : pe.caption);
                }
                java.util.Date d = (java.util.Date) availableFrom.getValue();
                Date sqlDate = new Date(d.getTime());

                Dao.addListingWithPhotos(me.id(), title.getText(), loc.getText(), rent,
                        (String) type.getSelectedItem(), desc.getText(),
                        (Integer) bedrooms.getValue(), (Integer) bathrooms.getValue(),
                        amenities.getText(), sqlDate, contactHours.getText(), phs, caps,
                        picked[0] == null ? null : picked[0][0], picked[0] == null ? null : picked[0][1]);

                title.setText(""); loc.setText(""); price.setText(""); desc.setText("");
                amenities.setText(""); contactHours.setText("");
                gallery.clear();
                picked[0] = null;
                pickedLbl.setText("Not set (students will not see a map)");
                pickedLbl.setForeground(C.MUTED);
                refresh();
                JOptionPane.showMessageDialog(this, "Listing published with " + phs.size() + " photos!");
            }));

            JPanel basics = Ui.card();
            basics.setLayout(new GridLayout(5, 1, 0, 2));
            basics.add(Ui.row(Ui.lbl("TITLE"), title, Ui.lbl("LOCATION"), loc,
                    Ui.lbl("RENT (RWF)"), price, type));
            basics.add(Ui.row(Ui.lbl("BEDROOMS"), bedrooms, Ui.lbl("BATHROOMS"), bathrooms,
                    Ui.lbl("AVAILABLE FROM"), availableFrom, Ui.lbl("CONTACT HOURS"), contactHours));
            basics.add(Ui.row(Ui.lbl("AMENITIES (water, wifi, parking...)"), amenities));
            basics.add(Ui.row(Ui.lbl("DETAILS"), desc));
            basics.add(Ui.row(Ui.lbl("MAP LOCATION"), pickBtn, pickedLbl));

            JPanel photosCard = Ui.card();
            photosCard.setLayout(new BorderLayout(0, 4));
            JLabel phTitle = new JLabel("House Photos (up to " + PhotoGallery.MAX_PHOTOS
                    + " - first is the cover, add captions, reorder with < >)");
            phTitle.setForeground(C.PRIMARY);
            phTitle.setFont(phTitle.getFont().deriveFont(Font.BOLD, 13f));
            photosCard.add(phTitle, BorderLayout.NORTH);
            photosCard.add(gallery, BorderLayout.CENTER);

            Btn toggle = new Btn("Available / Taken", C.ACCENT);
            toggle.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, lt);
                if (id > 0) { Dao.toggleAvailable(id, me.id()); refresh(); }
            }));

            Btn viewGallery = new Btn("View all photos & details", C.BLUE);
            viewGallery.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, lt);
                if (id < 0) return;
                int mr = Ui.selectedModelRow(lt);
                Ui.showListing(this, id, Ui.s(lm.getValueAt(mr, 1)), detailsOf(mr));
            }));

            Btn addPhotos = new Btn("Add more photos", C.BLUE);
            addPhotos.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, lt);
                if (id < 0) return;
                JFileChooser fc = imageChooser();
                fc.setMultiSelectionEnabled(true);
                if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
                int existing = Dao.photoCount(id);
                List<byte[]> batch = new ArrayList<>();
                for (File f : fc.getSelectedFiles()) {
                    if (existing + batch.size() >= PhotoGallery.MAX_PHOTOS) {
                        JOptionPane.showMessageDialog(this,
                                "Reached limit of " + PhotoGallery.MAX_PHOTOS + " photos.");
                        break;
                    }
                    batch.add(Img.prepare(f));
                }
                if (!batch.isEmpty()) {
                    Dao.addPhotos(id, batch);
                    refresh();
                    JOptionPane.showMessageDialog(this, batch.size() + " photo(s) added.");
                }
            }));

            Btn setLoc = new Btn("Set map location", C.BLUE);
            setLoc.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, lt);
                if (id < 0) return;
                double[] r = MapDialog.pick(this, Dao.coords(id));
                if (r != null) {
                    Dao.setLocation(id, me.id(), r[0], r[1]);
                    refresh();
                    JOptionPane.showMessageDialog(this, "Map location saved.");
                }
            }));

            Btn viewMap = new Btn("View on map", C.BLUE);
            viewMap.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, lt);
                if (id < 0) return;
                Ui.showMap(this, id, Ui.s(lm.getValueAt(Ui.selectedModelRow(lt), 1)));
            }));

            Btn del = new Btn("Delete", C.RED);
            del.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, lt);
                if (id > 0 && Ui.confirm(this, "Delete this listing and all its photos?", "Confirm")) {
                    Dao.deleteListing(id, me.id());
                    refresh();
                }
            }));

            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> refresh());

            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, Ui.scroll(lt), photos);
            split.setResizeWeight(1.0);
            split.setBorder(null);
            split.setOpaque(false);
            split.setPreferredSize(new Dimension(600, 340));

            JPanel top = new JPanel(new BorderLayout(0, 8));
            top.setOpaque(false);
            top.add(basics, BorderLayout.NORTH);
            top.add(photosCard, BorderLayout.CENTER);

            JPanel btns = new JPanel(new GridLayout(2, 1));
            btns.setOpaque(false);
            btns.add(Ui.row(add, toggle, del, ref));
            btns.add(Ui.row(viewGallery, addPhotos, setLoc, viewMap));

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(top, BorderLayout.NORTH);
            p.add(split, BorderLayout.CENTER);
            p.add(btns, BorderLayout.SOUTH);
            return Ui.page(p);
        }

        private JPanel inquiriesPanel() {
            Btn discuss = new Btn("Open discussion", C.BLUE);
            discuss.addActionListener(e -> {
                int mr = Ui.selectedModelRow(it);
                if (mr < 0) { JOptionPane.showMessageDialog(this, "Select an inquiry first."); return; }
                int id = ((Number) im.getValueAt(mr, 0)).intValue();
                new ChatDialog(this, me, id,
                        Ui.s(im.getValueAt(mr, 1)) + " - " + Ui.s(im.getValueAt(mr, 2))).setVisible(true);
            });
            Btn accept = new Btn("Accept (share my phone)", C.GREEN);
            accept.addActionListener(e -> decide("ACCEPTED"));
            Btn reject = new Btn("Reject", C.RED);
            reject.addActionListener(e -> decide("REJECTED"));
            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> refresh());

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(Ui.scroll(it), BorderLayout.CENTER);
            p.add(Ui.row(discuss, accept, reject, ref), BorderLayout.SOUTH);
            return p;
        }

        private void decide(String status) {
            Ui.run(this, () -> {
                int id = Ui.selectedId(this, it);
                if (id > 0) { Dao.setInquiryStatus(id, status, me.id()); refresh(); }
            });
        }
    }

    // =====================================================================
    // STUDENT DASHBOARD
    // =====================================================================
    static class StudentFrame extends JFrame {
        private final User me;
        private final DefaultTableModel sm = Ui.model("ID", "Title", "Location", "Rent (RWF)", "Type",
                "Landlord", "Photos", "Description");
        private final DefaultTableModel fm = Ui.model("ID", "Title", "Location", "Rent (RWF)", "Type",
                "Landlord", "Photos", "Description");
        private final DefaultTableModel im = Ui.model("ID", "Listing", "Location", "Landlord",
                "Landlord phone", "My message", "Status");
        private final JTable st = Ui.grid(sm), ft = Ui.grid(fm), it = Ui.grid(im);
        private final PhotoPanel photos = new PhotoPanel();
        private final JTextField locField = Ui.field(14), maxField = Ui.field(8);
        private final JCheckBox verifiedOnly = new JCheckBox("Verified landlords only");

        StudentFrame(User u) {
            super("Student housing finder - " + u.name());
            this.me = u;
            verifiedOnly.setOpaque(false);
            JTabbedPane tabs = Ui.tabs();
            tabs.add("Find Housing", searchPanel());
            tabs.add("My Favorites", favoritesPanel());
            tabs.add("My Inquiries & Discussion", inquiriesPanel());
            setLayout(new BorderLayout());
            add(Ui.header(this, "Find Your Home", u), BorderLayout.NORTH);
            add(tabs, BorderLayout.CENTER);
            setSize(1180, 780);
            setLocationRelativeTo(null);
            Ui.guardClose(this);
            st.getSelectionModel().addListSelectionListener(e -> {
                if (!e.getValueIsAdjusting()) showSelected(st, sm);
            });
            ft.getSelectionModel().addListSelectionListener(e -> {
                if (!e.getValueIsAdjusting()) showSelected(ft, fm);
            });
            search();
            loadFavorites();
            loadInquiries();
        }

        private String detailsOf(DefaultTableModel model, int mr) {
            return Ui.s(model.getValueAt(mr, 1)) + "\n" + Ui.s(model.getValueAt(mr, 2)) + "  -  "
                    + Ui.s(model.getValueAt(mr, 3)) + " RWF / month\n" + Ui.s(model.getValueAt(mr, 4))
                    + "\nLandlord: " + Ui.s(model.getValueAt(mr, 5)) + "\n\n" + Ui.s(model.getValueAt(mr, 7));
        }

        private void showSelected(JTable table, DefaultTableModel model) {
            int mr = Ui.selectedModelRow(table);
            if (mr < 0) return;
            int id = ((Number) model.getValueAt(mr, 0)).intValue();
            String d = detailsOf(model, mr);
            int count = 0;
            try { count = Dao.photoCount(id); } catch (SQLException ignored) {}
            try { photos.display(Dao.photo(id), d, count); }
            catch (SQLException ex) { photos.display(null, d, count); }
        }

        private void search() {
            Ui.run(this, () -> {
                int max = Integer.MAX_VALUE;
                String m = maxField.getText().trim();
                if (!m.isEmpty()) {
                    try { max = Integer.parseInt(m); }
                    catch (NumberFormatException x) { throw new Exception("Max rent must be a number."); }
                }
                Ui.fill(sm, Dao.search(locField.getText(), max, verifiedOnly.isSelected()));
                photos.display(null, "Select a listing to see its photo and details.", 0);
            });
        }

        private void loadFavorites() {
            Ui.run(this, () -> Ui.fill(fm, Dao.myFavorites(me.id())));
        }

        private void loadInquiries() {
            Ui.run(this, () -> Ui.fill(im, Dao.studentInquiries(me.id())));
        }

        private void openDetail(JTable table, DefaultTableModel model) {
            Ui.run(this, () -> {
                int id = Ui.selectedId(this, table);
                if (id < 0) return;
                int mr = Ui.selectedModelRow(table);
                Ui.showListing(this, id, Ui.s(model.getValueAt(mr, 1)), detailsOf(model, mr));
            });
        }

        private void openMap(JTable table, DefaultTableModel model) {
            Ui.run(this, () -> {
                int id = Ui.selectedId(this, table);
                if (id < 0) return;
                Ui.showMap(this, id, Ui.s(model.getValueAt(Ui.selectedModelRow(table), 1)));
            });
        }

        private void report(JTable table) {
            Ui.run(this, () -> {
                int id = Ui.selectedId(this, table);
                if (id < 0) return;
                JComboBox<String> reason = new JComboBox<>(new String[]{"Fake listing", "Wrong price",
                        "Wrong location", "Already taken", "Scam / asks money upfront", "Other"});
                JTextArea details = new JTextArea(4, 28);
                details.setLineWrap(true);
                details.setWrapStyleWord(true);
                JPanel p = new JPanel(new BorderLayout(0, 6));
                p.add(reason, BorderLayout.NORTH);
                p.add(new JScrollPane(details), BorderLayout.CENTER);
                if (JOptionPane.showConfirmDialog(this, p, "Report this listing",
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
                Dao.reportListing(id, me.id(), (String) reason.getSelectedItem(), details.getText());
                JOptionPane.showMessageDialog(this, "Report sent. The administrator will review it.");
            });
        }

        private JComponent searchPanel() {
            Btn go = new Btn("Search", C.PRIMARY);
            go.addActionListener(e -> search());
            Btn reset = new Btn("Reset", C.MUTED);
            reset.addActionListener(e -> {
                locField.setText(""); maxField.setText(""); verifiedOnly.setSelected(false); search();
            });

            JPanel filter = Ui.card();
            filter.setLayout(new FlowLayout(FlowLayout.LEFT, 8, 4));
            filter.add(Ui.lbl("LOCATION / AREA")); filter.add(locField);
            filter.add(Ui.lbl("MAX RENT (RWF)")); filter.add(maxField);
            filter.add(verifiedOnly);
            filter.add(go);
            filter.add(reset);

            Btn inquire = new Btn("Send inquiry", C.ACCENT);
            inquire.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, st);
                if (id < 0) return;
                String msg = JOptionPane.showInputDialog(this, "Message to landlord:",
                        "I am interested in this room.");
                if (msg == null) return;
                Dao.sendInquiry(id, me.id(), msg);
                JOptionPane.showMessageDialog(this, "Inquiry sent.");
                loadInquiries();
            }));

            Btn viewAll = new Btn("View all photos & details", C.BLUE);
            viewAll.addActionListener(e -> openDetail(st, sm));

            Btn mapBtn = new Btn("View on map", C.BLUE);
            mapBtn.addActionListener(e -> openMap(st, sm));

            Btn fav = new Btn("Toggle favorite", C.ACCENT);
            fav.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, st);
                if (id > 0) {
                    Dao.toggleFavorite(me.id(), id);
                    loadFavorites();
                    JOptionPane.showMessageDialog(this, "Favorites updated.");
                }
            }));

            Btn rep = new Btn("Report listing", C.RED);
            rep.addActionListener(e -> report(st));

            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, Ui.scroll(st), photos);
            split.setResizeWeight(1.0);
            split.setBorder(null);
            split.setOpaque(false);
            split.setPreferredSize(new Dimension(600, 320));

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(filter, BorderLayout.NORTH);
            p.add(split, BorderLayout.CENTER);
            p.add(Ui.row(inquire, viewAll, mapBtn, fav, rep), BorderLayout.SOUTH);
            return Ui.page(p);
        }

        private JPanel favoritesPanel() {
            Btn viewAll = new Btn("View all photos & details", C.BLUE);
            viewAll.addActionListener(e -> openDetail(ft, fm));
            Btn mapBtn = new Btn("View on map", C.BLUE);
            mapBtn.addActionListener(e -> openMap(ft, fm));
            Btn remove = new Btn("Remove from favorites", C.RED);
            remove.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, ft);
                if (id > 0) { Dao.toggleFavorite(me.id(), id); loadFavorites(); }
            }));
            Btn rep = new Btn("Report listing", C.RED);
            rep.addActionListener(e -> report(ft));
            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> loadFavorites());

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(Ui.scroll(ft), BorderLayout.CENTER);
            p.add(Ui.row(viewAll, mapBtn, remove, rep, ref), BorderLayout.SOUTH);
            return p;
        }

        private JPanel inquiriesPanel() {
            Btn discuss = new Btn("Open discussion", C.BLUE);
            discuss.addActionListener(e -> {
                int mr = Ui.selectedModelRow(it);
                if (mr < 0) { JOptionPane.showMessageDialog(this, "Select an inquiry first."); return; }
                int id = ((Number) im.getValueAt(mr, 0)).intValue();
                new ChatDialog(this, me, id,
                        Ui.s(im.getValueAt(mr, 1)) + " - " + Ui.s(im.getValueAt(mr, 3))).setVisible(true);
            });
            Btn review = new Btn("Leave a review", C.ACCENT);
            review.addActionListener(e -> Ui.run(this, () -> {
                int mr = Ui.selectedModelRow(it);
                if (mr < 0) { JOptionPane.showMessageDialog(this, "Select an inquiry first."); return; }
                String status = Ui.s(im.getValueAt(mr, 6));
                if (!status.equals("ACCEPTED"))
                    throw new Exception("You can only review a landlord after they accept you.");
                String listingTitle = Ui.s(im.getValueAt(mr, 1));
                String ratingStr = JOptionPane.showInputDialog(this, "Rating (1-5 stars):", "5");
                if (ratingStr == null) return;
                int rating;
                try { rating = Integer.parseInt(ratingStr.trim()); }
                catch (NumberFormatException x) { throw new Exception("Rating must be a number 1-5."); }
                String comment = JOptionPane.showInputDialog(this, "Your comment:", "");
                if (comment == null) return;
                int listingId = -1;
                List<Object[]> found = Dao.rows(
                        "SELECT l.id FROM listings l JOIN inquiries i ON i.listing_id=l.id " +
                        "WHERE i.id=? AND i.student_id=?", ((Number) im.getValueAt(mr, 0)).intValue(), me.id());
                if (!found.isEmpty()) listingId = ((Number) found.get(0)[0]).intValue();
                if (listingId < 0) throw new Exception("Could not identify the listing.");
                Dao.addReview(listingId, me.id(), rating, comment);
                JOptionPane.showMessageDialog(this, "Thank you! Review saved for " + listingTitle + ".");
            }));
            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> loadInquiries());

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(Ui.scroll(it), BorderLayout.CENTER);
            p.add(Ui.row(discuss, review, ref), BorderLayout.SOUTH);
            return p;
        }
    }

    // =====================================================================
    // ADMINISTRATOR DASHBOARD
    // verify landlords, remove fake listings, manage accounts, review reports, statistics
    // =====================================================================
    static class AdminFrame extends JFrame {
        interface IdAction { void apply(int id) throws Exception; }

        private final User me;
        private final JPanel statsGrid = new JPanel(new GridLayout(0, 4, 12, 12));
        private final DefaultTableModel areaM = Ui.model("ID", "Area", "Listings", "Average rent (RWF)");
        private final String[] accCols = {"ID", "Name", "Email", "Phone", "Role", "Verified", "Active", "Listings", "Joined"};
        private final DefaultTableModel landM = Ui.model(accCols), accM = Ui.model(accCols);
        private final DefaultTableModel listM = Ui.model("ID", "Title", "Location", "Rent (RWF)", "Type",
                "Landlord", "Verified", "Available", "Open reports", "Description");
        private final DefaultTableModel repM = Ui.model("ID", "Listing", "Landlord", "Reported by",
                "Reason", "Details", "Status", "Date");
        private final JTable areaT = Ui.grid(areaM), landT = Ui.grid(landM), accT = Ui.grid(accM),
                listT = Ui.grid(listM), repT = Ui.grid(repM);
        private final JTextField landQ = Ui.field(16), accQ = Ui.field(16);
        private final JCheckBox openOnly = new JCheckBox("Open reports only", true);

        AdminFrame(User u) {
            super("Administrator - " + u.name());
            this.me = u;
            openOnly.setOpaque(false);
            JTabbedPane tabs = Ui.tabs();
            tabs.add("Overview & Statistics", overviewPanel());
            tabs.add("Landlord Verification", landlordsPanel());
            tabs.add("Accounts", accountsPanel());
            tabs.add("Listings", listingsPanel());
            tabs.add("Reported Houses", reportsPanel());
            setLayout(new BorderLayout());
            add(Ui.header(this, "Administrator Dashboard", u), BorderLayout.NORTH);
            add(tabs, BorderLayout.CENTER);
            setSize(1180, 780);
            setLocationRelativeTo(null);
            Ui.guardClose(this);
            refreshAll();
        }

        private void refreshAll() {
            Ui.run(this, () -> {
                statsGrid.removeAll();
                for (Map.Entry<String, String> e : Dao.stats().entrySet())
                    statsGrid.add(statCard(e.getKey(), e.getValue(),
                            e.getKey().equals("Open reports") ? C.RED : C.PRIMARY));
                statsGrid.revalidate();
                statsGrid.repaint();
                Ui.fill(areaM, Dao.areaStats());
                Ui.fill(landM, Dao.accounts(landQ.getText(), "LANDLORD"));
                Ui.fill(accM, Dao.accounts(accQ.getText(), null));
                Ui.fill(listM, Dao.adminListings());
                Ui.fill(repM, Dao.reports(openOnly.isSelected()));
            });
        }

        private JPanel statCard(String title, String value, Color col) {
            JPanel p = new JPanel(new BorderLayout(0, 4));
            p.setBackground(Color.WHITE);
            p.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(C.BORDER, 1, true), new EmptyBorder(12, 14, 12, 14)));
            JLabel v = new JLabel(value);
            v.setForeground(col);
            v.setFont(v.getFont().deriveFont(Font.BOLD, 22f));
            JLabel t = new JLabel(title);
            t.setForeground(C.MUTED);
            p.add(v, BorderLayout.CENTER);
            p.add(t, BorderLayout.SOUTH);
            return p;
        }

        /** Runs an action on the selected row of a table, optionally after a confirmation. */
        private void doOn(JTable t, String confirm, IdAction a) {
            Ui.run(this, () -> {
                int id = Ui.selectedId(this, t);
                if (id < 0) return;
                if (confirm != null && !Ui.confirm(this, confirm, "Please confirm")) return;
                a.apply(id);
                refreshAll();
            });
        }

        private JComponent overviewPanel() {
            Btn ref = new Btn("Refresh statistics", C.PRIMARY);
            ref.addActionListener(e -> refreshAll());
            JLabel areaTitle = new JLabel("Listings by area");
            areaTitle.setForeground(C.PRIMARY);
            areaTitle.setFont(areaTitle.getFont().deriveFont(Font.BOLD, 15f));

            JPanel areaPanel = new JPanel(new BorderLayout(0, 6));
            areaPanel.setOpaque(false);
            areaPanel.add(areaTitle, BorderLayout.NORTH);
            JScrollPane as = Ui.scroll(areaT);
            as.setPreferredSize(new Dimension(600, 240));
            areaPanel.add(as, BorderLayout.CENTER);

            JPanel stack = new JPanel(new BorderLayout(0, 14));
            stack.setOpaque(false);
            stack.add(statsGrid, BorderLayout.NORTH);
            stack.add(areaPanel, BorderLayout.CENTER);

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(14, 14, 14, 14));
            p.add(stack, BorderLayout.CENTER);
            p.add(Ui.row(ref), BorderLayout.SOUTH);
            return Ui.page(p);
        }

        private JPanel searchBar(JTextField q, Btn... extra) {
            Btn go = new Btn("Search", C.PRIMARY);
            go.addActionListener(e -> refreshAll());
            JPanel card = Ui.card();
            card.setLayout(new FlowLayout(FlowLayout.LEFT, 8, 4));
            card.add(Ui.lbl("SEARCH NAME / EMAIL"));
            card.add(q);
            card.add(go);
            for (Btn b : extra) card.add(b);
            return card;
        }

        private JPanel landlordsPanel() {
            Btn verify = new Btn("Verify landlord", C.GREEN);
            verify.addActionListener(e -> doOn(landT, null, id -> Dao.setVerified(id, true)));
            Btn revoke = new Btn("Revoke verification", C.ACCENT);
            revoke.addActionListener(e -> doOn(landT, "Revoke this landlord's verification?",
                    id -> Dao.setVerified(id, false)));
            Btn suspend = new Btn("Suspend", C.RED);
            suspend.addActionListener(e -> doOn(landT, "Suspend this landlord? They will not be able to log in "
                    + "and their listings will be hidden.", id -> Dao.setActive(id, false)));
            Btn activate = new Btn("Activate", C.BLUE);
            activate.addActionListener(e -> doOn(landT, null, id -> Dao.setActive(id, true)));
            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> refreshAll());

            JLabel hint = new JLabel("Check each landlord (phone / ID / ownership) before verifying. "
                    + "Verified landlords show a [Verified] badge to students.");
            hint.setForeground(C.MUTED);

            JPanel top = new JPanel(new BorderLayout(0, 6));
            top.setOpaque(false);
            top.add(searchBar(landQ), BorderLayout.NORTH);
            top.add(hint, BorderLayout.SOUTH);

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(top, BorderLayout.NORTH);
            p.add(Ui.scroll(landT), BorderLayout.CENTER);
            p.add(Ui.row(verify, revoke, suspend, activate, ref), BorderLayout.SOUTH);
            return p;
        }

        private JPanel accountsPanel() {
            Btn suspend = new Btn("Suspend", C.RED);
            suspend.addActionListener(e -> doOn(accT, "Suspend this account?", id -> Dao.setActive(id, false)));
            Btn activate = new Btn("Activate", C.GREEN);
            activate.addActionListener(e -> doOn(accT, null, id -> Dao.setActive(id, true)));
            Btn reset = new Btn("Reset password", C.ACCENT);
            reset.addActionListener(e -> doOn(accT, "Reset this user's password to a new temporary one?", id -> {
                String temp = Dao.resetPassword(id);
                JTextField f = new JTextField(temp);
                f.setEditable(false);
                JOptionPane.showMessageDialog(this, new Object[]{"Temporary password (give it to the user):", f},
                        "Password reset", JOptionPane.INFORMATION_MESSAGE);
            }));
            Btn del = new Btn("Delete account", C.RED);
            del.addActionListener(e -> doOn(accT, "Permanently delete this account and ALL its listings, "
                    + "inquiries and messages?", Dao::deleteUser));
            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> refreshAll());

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(searchBar(accQ), BorderLayout.NORTH);
            p.add(Ui.scroll(accT), BorderLayout.CENTER);
            p.add(Ui.row(suspend, activate, reset, del, ref), BorderLayout.SOUTH);
            return p;
        }

        private String listingDetails(int mr) {
            return Ui.s(listM.getValueAt(mr, 1)) + "\n" + Ui.s(listM.getValueAt(mr, 2)) + "  -  "
                    + Ui.s(listM.getValueAt(mr, 3)) + " RWF / month\n" + Ui.s(listM.getValueAt(mr, 4))
                    + "\nLandlord: " + Ui.s(listM.getValueAt(mr, 5))
                    + " (verified: " + Ui.s(listM.getValueAt(mr, 6)) + ")\n\n" + Ui.s(listM.getValueAt(mr, 9));
        }

        private JComponent listingsPanel() {
            Btn view = new Btn("View photos & details", C.BLUE);
            view.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, listT);
                if (id < 0) return;
                int mr = Ui.selectedModelRow(listT);
                Ui.showListing(this, id, Ui.s(listM.getValueAt(mr, 1)), listingDetails(mr));
            }));
            Btn map = new Btn("View on map", C.BLUE);
            map.addActionListener(e -> Ui.run(this, () -> {
                int id = Ui.selectedId(this, listT);
                if (id < 0) return;
                Ui.showMap(this, id, Ui.s(listM.getValueAt(Ui.selectedModelRow(listT), 1)));
            }));
            Btn remove = new Btn("Remove listing", C.RED);
            remove.addActionListener(e -> doOn(listT, "Remove this listing permanently (fake or invalid)?",
                    Dao::adminRemoveListing));
            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> refreshAll());

            JLabel hint = new JLabel("Listings with open reports are shown first.");
            hint.setForeground(C.MUTED);

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(hint, BorderLayout.NORTH);
            p.add(Ui.scroll(listT), BorderLayout.CENTER);
            p.add(Ui.row(view, map, remove, ref), BorderLayout.SOUTH);
            return p;
        }

        private JPanel reportsPanel() {
            openOnly.addActionListener(e -> refreshAll());

            Btn view = new Btn("View listing", C.BLUE);
            view.addActionListener(e -> Ui.run(this, () -> {
                int rid = Ui.selectedId(this, repT);
                if (rid < 0) return;
                Integer lid = Dao.reportListingId(rid);
                if (lid == null) throw new Exception("This listing was already removed.");
                int mr = Ui.selectedModelRow(repT);
                String details = "Reported for: " + Ui.s(repM.getValueAt(mr, 4)) + "\n"
                        + Ui.s(repM.getValueAt(mr, 5)) + "\n\nReported by: " + Ui.s(repM.getValueAt(mr, 3));
                Ui.showListing(this, lid, Ui.s(repM.getValueAt(mr, 1)), details);
            }));
            Btn map = new Btn("View on map", C.BLUE);
            map.addActionListener(e -> Ui.run(this, () -> {
                int rid = Ui.selectedId(this, repT);
                if (rid < 0) return;
                Integer lid = Dao.reportListingId(rid);
                if (lid == null) throw new Exception("This listing was already removed.");
                Ui.showMap(this, lid, Ui.s(repM.getValueAt(Ui.selectedModelRow(repT), 1)));
            }));
            Btn remove = new Btn("Remove listing", C.RED);
            remove.addActionListener(e -> doOn(repT, "Remove the reported listing permanently?", rid -> {
                Integer lid = Dao.reportListingId(rid);
                if (lid == null) throw new Exception("This listing was already removed.");
                Dao.adminRemoveListing(lid);
                Dao.setReportStatus(rid, "ACTION_TAKEN");
            }));
            Btn suspend = new Btn("Suspend landlord", C.RED);
            suspend.addActionListener(e -> doOn(repT, "Suspend the landlord of this listing?", rid -> {
                Integer lid = Dao.reportListingId(rid);
                Integer landlord = lid == null ? null : Dao.landlordOfListing(lid);
                if (landlord == null) throw new Exception("This listing was already removed.");
                Dao.setActive(landlord, false);
                Dao.setReportStatus(rid, "ACTION_TAKEN");
            }));
            Btn dismiss = new Btn("Dismiss report", C.MUTED);
            dismiss.addActionListener(e -> doOn(repT, null, rid -> Dao.setReportStatus(rid, "DISMISSED")));
            Btn ref = new Btn("Refresh", C.PRIMARY);
            ref.addActionListener(e -> refreshAll());

            JPanel top = Ui.card();
            top.setLayout(new FlowLayout(FlowLayout.LEFT, 8, 4));
            top.add(openOnly);

            JPanel btns = new JPanel(new GridLayout(2, 1));
            btns.setOpaque(false);
            btns.add(Ui.row(view, map, remove));
            btns.add(Ui.row(suspend, dismiss, ref));

            JPanel p = new JPanel(new BorderLayout(0, 10));
            p.setBackground(C.BG);
            p.setBorder(new EmptyBorder(12, 14, 12, 14));
            p.add(top, BorderLayout.NORTH);
            p.add(Ui.scroll(repT), BorderLayout.CENTER);
            p.add(btns, BorderLayout.SOUTH);
            return p;
        }
    }
}
