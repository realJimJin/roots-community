import unittest
from datetime import date,timedelta
from roots.core import connect,submit,review,discover,withdraw
from roots.__main__ import render

class DirectoryTest(unittest.TestCase):
    def setUp(self):
        self.db=connect(":memory:")
        self.now=date(2026,12,27)
        self.data=dict(name="Fixture business (not real)",category="Groceries",town="Boston",website="https://example.invalid",address="Fixture address")
        self.evidence=dict(basis="owner public self-identification",source_url="https://example.invalid/evidence",checked_on=self.now.isoformat(),ownership_explicit=True,location_current=True,publication_permitted=True,address_public=True,reviewed_by_human=True,reviewer_note="TEST ONLY")
    def tearDown(self): self.db.close()
    def test_pending_hidden_and_private(self):
        i=submit(self.db,self.data)
        self.assertEqual(discover(self.db,today=self.now),[])
        review(self.db,i,self.evidence,self.now)
        rows=discover(self.db,today=self.now)
        self.assertEqual(len(rows),1)
        self.assertNotIn("reviewer_note",rows[0])
    def test_requires_each_attestation(self):
        i=submit(self.db,self.data)
        for field in ["ownership_explicit","location_current","publication_permitted","address_public","reviewed_by_human"]:
            bad=dict(self.evidence,**{field:False})
            with self.assertRaises(ValueError): review(self.db,i,bad,self.now)
        self.assertFalse(discover(self.db,today=self.now))
    def test_stale_and_future(self):
        i=submit(self.db,self.data)
        for d in [self.now-timedelta(days=91), self.now+timedelta(days=1)]:
            with self.assertRaises(ValueError): review(self.db,i,dict(self.evidence,checked_on=d.isoformat()),self.now)
        review(self.db,i,self.evidence,self.now)
        self.assertFalse(discover(self.db,today=self.now+timedelta(days=91)))
    def test_filters_and_withdraw(self):
        i=submit(self.db,self.data);review(self.db,i,self.evidence,self.now)
        self.assertEqual(len(discover(self.db,"fixture groceries","Groceries","Boston",self.now)),1)
        self.assertFalse(discover(self.db,"no-match",today=self.now))
        self.assertFalse(discover(self.db,town="Quincy",today=self.now))
        withdraw(self.db,i)
        self.assertFalse(discover(self.db,today=self.now))
        self.assertEqual(self.db.execute("SELECT name FROM listings WHERE id=?",(i,)).fetchone()[0],"Removed")
        with self.assertRaises(ValueError): review(self.db,i,self.evidence,self.now)
    def test_invalid_url_and_duplicate(self):
        with self.assertRaises(ValueError): submit(self.db,dict(self.data,website="javascript:alert(1)"))
        submit(self.db,self.data)
        with self.assertRaises(ValueError): submit(self.db,self.data)
    def test_escape_html(self):
        out=render([],'"><script>alert(1)</script>',"","")
        self.assertNotIn("<script>",out)
        self.assertIn("&lt;script&gt;",out)
    def test_explicit_basis(self):
        i=submit(self.db,self.data)
        with self.assertRaises(ValueError): review(self.db,i,dict(self.evidence,basis="inferred from cuisine"),self.now)
