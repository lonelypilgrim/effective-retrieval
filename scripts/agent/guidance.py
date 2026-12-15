"""Optional first-action instructions for the local ER companion."""
DESCRIPTION = ("Find a definition, file, matching line or code by behavior. Pass query. "
               "Returns paths and available lines. Check ambiguous results and description leads in source.")
EXAMPLES = (
    {"query": "InvoiceService"},
    {"query": "InvoiceService.java", "mode": "file"},
    {"query": "invoice.save()", "mode": "literal"},
    {"query": "retry failed payments", "mode": "description"},
)
GUIDE = """For an indexed code location, start with er_lookup. Give the smallest distinctive query.
Definition {"query":"InvoiceService"}
Filename {"query":"InvoiceService.java","mode":"file"}
Exact text {"query":"invoice.save()","mode":"literal"}
Behavior {"query":"retry failed payments","mode":"description"}
Confirm leads by reading the source. If you already have the file and line, read directly.
Use find for exhaustive path lists and grep for exhaustive text matches or incomplete coverage.
For unrelated questions, answer directly."""
