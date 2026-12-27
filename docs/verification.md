# Verification playbook

All residents are welcome. Review each suggestion before it appears in the directory. An entry's resource type determines what the reviewer must establish. Category describes its service.

## Intake

Use [private pilot setup](pilot.md) to define `pilot` against a dedicated enrolled database. Use the authenticated suggestion form or run this command with the submission stored outside Git.

```sh
pilot submit /private/path/submission.json
```

The command returns a pending listing ID. The following example is synthetic. Use it only in a disposable test database.

```json
{"name":"Fixture business (not real)","resource_type":"business","category":"Groceries","town":"Boston","website":"https://example.invalid","address":""}
```

Use the town and category options in the form. A suggestion can omit the website and public address. Confirm an official HTTPS business website before the owner challenge. If supplied, the website must use HTTPS without embedded credentials. Older submissions without `resource_type` default to `business`. The reviewer controls evidence, approval and map pins.

## Evidence and permission

1. Record a permitted public source and its check date. Do not scrape another directory or copy descriptions and photos. Verify current operation, location and category. Check relevant licenses where appropriate. A listing carries no endorsement.
2. Choose the correct evidence standard from the table. Confirm current ownership separately from founder history. Never infer ethnicity from names, language, appearance, cuisine or neighborhood. A generic minority certification is insufficient.
3. Check permission for display and export, including public coordinates if applicable. Omit residences and private contact details. Obtain an approved public statement if the available evidence is private.
4. Have a second reviewer check each pilot entry. Leave disputed records pending. Keep the review file outside Git. Follow the [two-reviewer procedure](pilot.md#require-independent-review) using `review-check` and `review-approve`. The single-review command applies only to the disposable preview. The software checks the fields and records the decision. Reviewers must establish the facts and permissions themselves.

| Resource type | Required `basis` in evidence JSON | Additional attestation |
|---|---|---|
| `business` | `owner public self-identification` or `explicit credible verification` of current Asian ownership | `ownership_explicit` |
| `credit_union`, `chess_club`, `organization` | `official organization source` establishing the type and activity | `type_confirmed` |

Community resources carry no ownership or ethnicity designation. Use `chess_club` for standard international chess.

For all types, include a public HTTPS `source_url`, a `checked_on` date in YYYY-MM-DD format and a private `reviewer_note` summarizing evidence and permission without personal identifiers. For an enrolled pilot, `publication_permitted` attests to display within the authorized audience. Export permission is separate. Set the applicable attestation above and `location_current`, `publication_permitted`, `address_public` and `reviewed_by_human` to JSON `true` only when established. For a listing with no address, confirm that no private address will appear.

### How a customer uses a place

In a review, set `visit_mode` and `visit_mode_verified` to a supported value and JSON true after checking the primary access method with a suitable source. Omit both if unknown. Suggestions cannot set a reviewed value. An unspecified record remains in general search and stays out of specific visit filters.

| Value | Meaning | Address |
| --- | --- | --- |
| `walk_in` | Walk-in storefront or branch | Public customer venue required |
| `appointment` | Book a visit first | Public customer venue required |
| `scheduled` | Club meeting, class or scheduled event | Public venue required |
| `delivery` | Goods delivered to the indicated town | Leave blank |
| `mobile` | Provider travels to the customer | Leave blank |
| `online` | Remote service or online ordering available locally | Leave blank |

Use the primary service town for address-free listings. Never turn a private workshop, kitchen, home or headquarters into a customer destination. A change of address requires a new submission and consent. Confirm regulated institutions against the appropriate registry. Check home improvement credentials for the work offered before approval. A category or access label gives no guarantee of membership, current opening hours, insurance or licensure.

### Optional map pin

Include numeric `latitude` and `longitude` together with `coordinates_verified` set to JSON `true` only after checking the submitted public address and permission to show its position. The schematic covers latitude 42.15 through 42.70 and longitude −71.50 through −70.85 inclusive. The bounds catch obvious errors. Reviewers must verify the actual location. Without a pin the listing remains searchable.

## Rechecks and removals

The check date must be within the past 90 days or today. Approval is current through the recheck date, 90 days after the earlier of owner confirmation and source check. Organizations use the source check date. After that day, the list, map and export hide the record. Use `pilot review-summary` to find overdue IDs and `pilot reopen LISTING_ID` to return one to pending for fresh review.

Check removal requests promptly. A request alone leaves an existing listing unchanged. Withdraw verified removals immediately, then resolve the request. Outstanding removal requests block reapproval of that record. Closing a request does not approve anything. Follow the [operator guide](operator.md) for corrections and replacements. Delete raw notes within 90 days of disposition and keep all private pilot data outside Git.

Review 5 businesses first, then aim for 25 distinct businesses. The proposed mix is 8 food, 5 grocery or retail, 4 fitness or education, 4 professional services and 4 other or healthcare businesses. Adjust based on evidence. Count each business once across locations and track community resources separately.
