# Spring Route-To-Table Playbook

Use this playbook when Java handling code reaches Spring bean wiring or DAO
configuration. Inspect `spring.bean` artifacts, `configured_as` links to Java
classes or factory methods, and explicit `injects` links before searching
persistence mappings.

Expected evidence is the project-root-relative Java or XML source path and the
bean declaration or injection line range. If bean wiring is ambiguous or
unresolved, keep the original result and return the diagnostic with the next
local surface to inspect. This playbook does not claim Java MVC route extraction;
routes must come from another module.
