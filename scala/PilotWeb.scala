// SPDX-License-Identifier: AGPL-3.0-or-later
package roots

import java.nio.charset.StandardCharsets.UTF_8
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import scala.jdk.CollectionConverters.*

/** Guests can always obtain the source. A new route defaults to private in a pilot. */
enum Visitor:
  case Preview, Guest, Member
  def allows(method: String, path: String, staticAsset: Boolean = false): Boolean = this match
    case Preview => path != "/login" && path != "/logout"
    case Guest =>
      (method == "GET" && (Set("/login", "/source", "/source.zip", "/license").contains(path)
        || staticAsset)) || (method == "POST" && path == "/login")
    case Member => path != "/login"

private final case class Visit(visitor: Visitor, session: String, csrf: String)

/** Only the web layer sees cookies. No credential goes into a URL, listing or log. */
private final class PilotWeb(access: Option[PilotAccess], port: Int):
  private val cookieName = s"__Host-roots-$port"
  private val key = new SecretKeySpec(new SecureRandom().generateSeed(32), "HmacSHA256")

  def cookie(value: String): String =
    val lifetime = if value.isEmpty then 0 else 8 * 60 * 60
    s"$cookieName=$value; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=$lifetime"

  def visit(headers: java.util.List[String]): Visit =
    val cookies = Option(headers).toVector.flatMap(_.asScala)
      .flatMap(_.split(";")).map(_.trim).filter(_.startsWith(cookieName + "="))
    val provided = if cookies.length == 1 then cookies.head.drop(cookieName.length + 1) else ""
    val visitor = access match
      case None => Visitor.Preview
      case Some(auth) if auth.valid(provided) => Visitor.Member
      case _ => Visitor.Guest
    val session = if visitor == Visitor.Member then provided else ""
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(key)
    val token = Base64.getUrlEncoder.withoutPadding.encodeToString(
      mac.doFinal(s"$visitor:$session".getBytes(UTF_8)))
    Visit(visitor, session, token)
