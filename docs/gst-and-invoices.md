# GST and invoices

GST is off by default and is set per branch by the owner under **GST & invoices**.
Restaurants should confirm their scheme, rate and GSTIN with their accountant first.

- **Regular scheme:** 5% or 18%, split equally into CGST and SGST (UTGST in union
  territories without a legislature). Prices can include GST, or have it added on top.
- **Composition scheme:** guests are not charged tax and the document is a bill of supply.
- Settings are versioned in `gst_profiles`. A table keeps the version active at its first
  order and a pickup order the version active at checkout, so old bills never change.
- Added GST is calculated after the coupon when checkout starts, and removed if ordering
  resumes. Orders paid before preparation have it added when they are placed.
  Each half is rounded to the nearest paisa.
- Invoice numbers look like `INV/2627/000001`. They are allocated in the payment
  transaction, without gaps, and restart each April (India time). Branches with the same
  GSTIN and prefix share one series.
- Added GST is not counted as sales in dashboards and analytics. Shift closeout totals
  include it because they match the money received.

Deploy the backend (migration `V1052`) before the frontend.

Not included: credit notes for refunds (the register shows the refunded amount), buyer
GSTIN on invoices, and e-invoicing.
