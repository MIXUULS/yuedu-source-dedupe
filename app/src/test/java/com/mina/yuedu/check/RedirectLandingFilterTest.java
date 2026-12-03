package com.mina.yuedu.check;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RedirectLandingFilterTest {
  @Test public void matchesParkingDomainsAndSubdomainsAtDnsBoundaries() {
    assertTrue(RedirectLandingFilter.isParkingHost("sedo.com"));
    assertTrue(RedirectLandingFilter.isParkingHost("SALE.PARKINGCREW.NET."));
    assertFalse(RedirectLandingFilter.isParkingHost("notsedo.com"));
    assertFalse(RedirectLandingFilter.isParkingHost("sedo.com.example"));
    assertFalse(RedirectLandingFilter.isParkingHost(null));
  }

  @Test public void matchesKnownParkingServiceLandingHosts() {
    String[] hosts = {
        "sedoparking.com",
        "cashparking.com",
        "ns1.abovedomains.com",
        "domain-is-4-sale-at-domainmarket.com",
        "dsredirection.com",
        "dsredirect.com",
        "dsredirects.com",
        "domainnamesales.com",
        "ztomy.com",
        "fastpark.net",
        "rookdns.com",
        "trafficz.com",
        "pql.net",
        "putoppose.net",
        "parked.com",
        "name-services.com",
        "smartname.com",
        "namefind.com",
        "domain.io",
        "park.do",
        "parktons.com",
        "domainprofi.de",
        "domainist.com",
        "sonexo.com",
        "sonexo.eu",
        "undeveloped.com",
        "domainhasexpired.com"
    };
    for (String host : hosts) {
      assertTrue("应识别停放服务主机：" + host,
          RedirectLandingFilter.isParkingHost(host));
    }
  }

  @Test public void recognizesExplicitSaleExpiryAndBlockHeadings() {
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml(
        "<TITLE>Example: domain <b>is</b>&nbsp;for sale</TITLE>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<h2>Buy this domain</h2>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<h1>This domain is parked</h1>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<title>Domain for sale</title>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<h2>This domain has expired</h2>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml(
        "<title>This website is for sale</title>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<h1>此域名可出售</h1>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<h1>该域名正在出售</h1>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<title>域名已过期</title>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<h1>该网站已被拦截</h1>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml("<title>国家反诈中心</title>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml(
        "<body>此域名可出售，请联系域名注册商</body>"));
    assertTrue(RedirectLandingFilter.isParkingOrBlockedHtml(
        "<body>该网址已被拦截</body>"));
  }

  @Test public void ignoresOrdinaryTextAndNonVisibleMarkup() {
    assertFalse(RedirectLandingFilter.isParkingOrBlockedHtml(
        "<title>国家反诈中心发布安全提示</title><p>买书不是域名交易</p>"
            + "<!--<h1>该网站已被拦截</h1>--><script>var t = '<h1>域名已过期</h1>';</script>"));
    assertFalse(RedirectLandingFilter.isParkingOrBlockedHtml(
        "<body><p>This domain is parked</p><p>Domain for sale is a common phrase.</p></body>"));
    assertFalse(RedirectLandingFilter.isParkingOrBlockedHtml(null));
  }
}
