// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.nio.charset.StandardCharsets.US_ASCII
import java.security.{MessageDigest, SecureRandom}
import java.sql.{DriverManager, PreparedStatement}
import java.time.{Clock, Duration, Instant}
import java.util.{Base64, UUID}
import scala.util.Using

/** Local pilot admission. One invitation becomes at most one browser session.
  * The operator uses the random row ID to revoke access. No names, browser
  * metadata, raw credentials or directory activity are stored here.
  */
final class PilotAccess(path: String, clock: Clock = Clock.systemUTC()) extends AutoCloseable:
  private val inviteLife = Duration.ofHours(48).toMillis
  private val sessionLife = Duration.ofHours(8).toMillis
  private val reviewerLife = Duration.ofDays(90).toMillis
  private val random = new SecureRandom()
  private val format = "[a-zA-Z0-9_-]{43}".r
  private val db = DriverManager.getConnection("jdbc:sqlite:" + path)
  try
    Using.resource(db.createStatement()) { stmt =>
      stmt.execute("PRAGMA busy_timeout=5000")
      stmt.execute("""CREATE TABLE IF NOT EXISTS pilot_access(
        id TEXT PRIMARY KEY,
        status TEXT NOT NULL CHECK(status IN ('invited','active','signed_out','revoked')),
        digest BLOB UNIQUE,
        starts_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL CHECK(expires_at > starts_at),
        CHECK((status IN ('invited','active') AND digest IS NOT NULL AND length(digest)=32)
          OR (status IN ('signed_out','revoked') AND digest IS NULL))
      )""")
      stmt.execute("""CREATE TABLE IF NOT EXISTS reviewer_access(
        id TEXT PRIMARY KEY,
        digest BLOB UNIQUE CHECK(digest IS NULL OR length(digest)=32),
        starts_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL CHECK(expires_at > starts_at)
      )""")
    }
  catch
    case problem: Throwable =>
      db.close()
      throw problem

  override def close(): Unit = synchronized { db.close() }

  private def secret(): String =
    val bytes = new Array[Byte](32)
    random.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding().encodeToString(bytes)

  private def wellFormed(value: String): Boolean =
    value != null && value.length == 43 && format.matches(value)

  // Random 256-bit bearer credentials, never user-selected passwords.
  private def digest(kind: String, value: String): Array[Byte] =
    MessageDigest.getInstance("SHA-256").digest((kind + ":" + value).getBytes(US_ASCII))

  private def query[A](sql: String)(body: PreparedStatement => A): A =
    Using.resource(db.prepareStatement(sql))(body)

  private def live(status: String, hash: Array[Byte], now: Long): Boolean =
    query("""SELECT 1 FROM pilot_access
      WHERE status=? AND digest=? AND starts_at<=? AND expires_at>?""") { stmt =>
      stmt.setString(1, status)
      stmt.setBytes(2, hash)
      stmt.setLong(3, now)
      stmt.setLong(4, now)
      Using.resource(stmt.executeQuery())(_.next())
    }

  // Loopback clients share one IP. Bound expensive lookups with fixed, randomly
  // partitioned counters so a repeated wrong code cannot lock out the entire pilot.
  // An invalid submission never creates a database record or takes a write lock.
  private val partitionSalt = random.generateSeed(16)
  private val failures = Array.fill(256)(0)
  private var window = clock.millis()

  private def partition(hash: Array[Byte], now: Long): Int =
    if now < window || now - window >= 10000L then
      java.util.Arrays.fill(failures, 0)
      window = now
    val md = MessageDigest.getInstance("SHA-256")
    md.update(partitionSalt)
    md.digest(hash)(0) & 255

  private def issue(sql: String, kind: String, lifetime: Long): (String, String) = synchronized {
    val id = UUID.randomUUID().toString
    val token = secret()
    val now = clock.millis()
    query(sql) { stmt =>
      stmt.setString(1, id)
      stmt.setBytes(2, digest(kind, token))
      stmt.setLong(3, now)
      stmt.setLong(4, now + lifetime)
      stmt.executeUpdate()
    }
    (id, token)
  }

  /** Return the revocation ID and a one-use secret, shown only at issuance. */
  def invite(): (String, String) =
    issue("""INSERT INTO pilot_access(id,status,digest,starts_at,expires_at)
      VALUES(?,'invited',?,?,?)""", "invite", inviteLife)

  /** Reviewer credentials belong exclusively to the trusted operator CLI.
    * Never accept these secrets via the browser or return them in the roster.
    */
  def reviewerIssue(): (String, String) =
    issue("""INSERT INTO reviewer_access(id,digest,starts_at,expires_at)
      VALUES(?,?,?,?)""", "reviewer", reviewerLife)

  def reviewerId(secret: String): Option[String] = synchronized {
    if !wellFormed(secret) then None
    else
      val now = clock.millis()
      query("SELECT id FROM reviewer_access WHERE digest=? AND starts_at<=? AND expires_at>?") { stmt =>
        stmt.setBytes(1, digest("reviewer", secret))
        stmt.setLong(2, now)
        stmt.setLong(3, now)
        Using.resource(stmt.executeQuery())(rows => Option.when(rows.next())(rows.getString("id")))
      }
  }

  /** Re-check liveness by the already authenticated ID, never authenticate by ID alone. */
  private[roots] def reviewerActive(id: String): Boolean = synchronized {
    val now = clock.millis()
    query("""SELECT 1 FROM reviewer_access
      WHERE id=? AND digest IS NOT NULL AND starts_at<=? AND expires_at>?""") { stmt =>
      stmt.setString(1, id)
      stmt.setLong(2, now)
      stmt.setLong(3, now)
      Using.resource(stmt.executeQuery())(_.next())
    }
  }

  def reviewerRevoke(id: String): Unit = synchronized {
    query("UPDATE reviewer_access SET digest=NULL WHERE id=?") { stmt =>
      stmt.setString(1, id)
      if stmt.executeUpdate() != 1 then throw new IllegalArgumentException("Unknown reviewer ID")
    }
  }

  /** Operator-only inventory; never return bearer secrets, digests or identities. */
  def reviewerRoster(): ujson.Value = synchronized {
    val now = clock.millis()
    val entries = ujson.Arr()
    query("""SELECT id,expires_at,
      CASE WHEN digest IS NULL THEN 'revoked'
           WHEN starts_at>? THEN 'not-yet-valid'
           WHEN expires_at<=? THEN 'expired'
           ELSE 'active' END AS status
      FROM reviewer_access ORDER BY starts_at,id""") { stmt =>
      stmt.setLong(1, now)
      stmt.setLong(2, now)
      Using.resource(stmt.executeQuery()) { rows =>
        while rows.next() do
          entries.value += ujson.Obj(
            "id" -> rows.getString("id"),
            "status" -> rows.getString("status"),
            "expires_at" -> Instant.ofEpochMilli(rows.getLong("expires_at")).toString
          )
      }
    }
    entries
  }

  def redeem(secret: String): Option[String] = synchronized {
    if !wellFormed(secret) then None
    else
      val hash = digest("invite", secret)
      val now = clock.millis()
      val slot = partition(hash, now)
      if failures(slot) >= 8 then None
      else if !live("invited", hash, now) then
        failures(slot) += 1
        None
      else
        val session = this.secret()
        // The conditional replacement is the authorization decision. Concurrent
        // processes may pass the read above, but only one can consume the invite.
        val updated = query("""UPDATE pilot_access SET status='active',digest=?,starts_at=?,expires_at=?
          WHERE status='invited' AND digest=? AND starts_at<=? AND expires_at>?""") { stmt =>
          stmt.setBytes(1, digest("session", session))
          stmt.setLong(2, now)
          stmt.setLong(3, now + sessionLife)
          stmt.setBytes(4, hash)
          stmt.setLong(5, now)
          stmt.setLong(6, now)
          stmt.executeUpdate()
        }
        Option.when(updated == 1)(session)
  }

  def valid(session: String): Boolean = synchronized {
    wellFormed(session) && live("active", digest("session", session), clock.millis())
  }

  def logout(session: String): Unit = synchronized {
    if wellFormed(session) then
      val hash = digest("session", session)
      if live("active", hash, clock.millis()) then
        query("UPDATE pilot_access SET status='signed_out',digest=NULL WHERE status='active' AND digest=?") { stmt =>
          stmt.setBytes(1, hash)
          stmt.executeUpdate()
        }
  }

  def revoke(id: String): Unit = synchronized {
    query("UPDATE pilot_access SET status='revoked',digest=NULL WHERE id=?") { stmt =>
      stmt.setString(1, id)
      if stmt.executeUpdate() != 1 then throw new IllegalArgumentException("Unknown pilot invitation ID")
    }
  }

  def roster(): ujson.Value = synchronized {
    val now = clock.millis()
    val entries = ujson.Arr()
    query("SELECT id,status,expires_at FROM pilot_access ORDER BY starts_at,id") { stmt =>
      Using.resource(stmt.executeQuery()) { rows =>
        while rows.next() do
          val saved = rows.getString("status")
          val expiry = rows.getLong("expires_at")
          val ended = expiry <= now && (saved == "invited" || saved == "active")
          entries.value += ujson.Obj(
            "id" -> rows.getString("id"),
            "status" -> (if ended then "expired" else saved),
            "expires_at" -> Instant.ofEpochMilli(expiry).toString
          )
      }
    }
    entries
  }
