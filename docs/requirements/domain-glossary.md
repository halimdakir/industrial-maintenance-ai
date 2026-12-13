# Industrial Maintenance AI | English–French domain glossary

**Draft 0.1 · For review**

The [business vision and scope](business-vision-and-scope.md) defines the approved pilot. This draft proposes shared terms for its English specifications and French customer and staff interfaces. The relationships describe the business. The questions at the end identify rules that still need a decision.

## Customers and equipment

| English | Français | Meaning in the pilot |
|---|---|---|
| Maintenance provider | Prestataire de maintenance | Company that coordinates work across independent customers. |
| Customer organization | Entreprise cliente | Company whose records form a separate tenant. It can operate several sites. |
| Site | Site industriel | Factory where the customer operates equipment. |
| Production line | Ligne de production | Group of machines at a site. A line name alone can be ambiguous. |
| Manufacturer | Fabricant | Company that identifies a machine model or part and supplies technical references. |
| Machine model | Modèle de machine | Manufacturer’s design. Several installed machines can share one model. |
| Installed machine | Machine installée | Individual unit identified at its operating site. Record its legal owner separately. |
| Asset label | Repère de la machine | Identifier displayed on the unit to help staff distinguish it from similar machines. |
| Configuration revision | Révision de la configuration | Record of the components fitted to a machine at a given time. A retrofit can change which manual or part applies. |

## From a breakdown report to completed work

| English | Français | Meaning in the pilot |
|---|---|---|
| Breakdown | Panne | Loss of a machine function reported by the customer. The cause may still be unknown. |
| Breakdown report | Signalement de panne | One incoming report. Support records who reported it, who entered it, when and through which channel. |
| Service request | Demande d’intervention | The customer’s need, tracked under a stable reference. The baseline also calls this a *case*. Multiple contacts can concern the same request. |
| Work order | Ordre de travail (OT) | Authorization for a defined scope of work. Retain the contract revision and coverage decision used to authorize it. |
| Coverage decision | Décision de prise en charge contractuelle | Determination of whether the applicable agreement covers the work. Work outside coverage requires commercial authorization before assignment. |
| Assignment | Affectation | Responsibility given to a technician or subcontractor for authorized work. Reassignment ends access derived from the previous assignment. A subcontractor’s scope must have an expiry. |
| Intervention | Intervention | Actual service session. An on-site visit is a *visite sur site*. One work order can require several visits. |
| Intervention report | Compte rendu d’intervention | Record of findings, work performed, outcome and remaining actions for a session. |
| Follow-up action | Action de suivi | Outstanding task with a responsible person or team, such as confirming part availability. |
| Technical resolution | Résolution technique | The reported fault has been resolved. A completed visit alone leaves this question open. |
| Request closure | Clôture de la demande | Service manager’s recorded decision to end case handling. A customer declining further work and a technical resolution are distinct outcomes. |

## Customer communication and access

| English | Français | Meaning in the pilot |
|---|---|---|
| Reporter | Auteur du signalement | Person who contacted support. An unverified caller can report a problem without gaining access to an existing case. |
| Verified requester | Demandeur vérifié | Person whose identity support has verified and linked to the request. Case access is checked separately. |
| Designated contact | Contact habilité | Customer contact nominated to receive updates, subject to current site, equipment and case permissions. |
| Customer update | Point de situation communiqué au client | Customer-facing account of status and next action. Preserve each revision and link any correction to its predecessor. |
| Delivery attempt | Tentative de notification | Attempt to deliver a specific update to a recipient through a recorded channel. The outcome can be confirmed, failed or unknown. |
| Customer acceptance | Acceptation des travaux par le client | Explicit acceptance of completed work when required. Delivery confirmation and silence cannot establish acceptance. |

Under [decision D2](business-vision-and-scope.md#2-operating-decisions), the verified requester and designated contacts need current site and equipment access. Restricted cases also require an explicit case grant. Internal notes, private contact details and supplier costs stay outside the customer view.

## Parts and external records

| English | Français | Meaning in the pilot |
|---|---|---|
| Spare part | Pièce de rechange | Component required for the work. The maintenance engineer validates compatibility with the installed configuration. |
| Manufacturer part number | Référence fabricant | Identifier assigned to a part by its manufacturer. |
| ERP item reference | Référence article dans l’ERP | Identifier in the provider’s parts catalogue. The ERP owns local stock, reservations and purchasing. |
| Supplier item reference | Référence fournisseur | Identifier used by a supplier for a commercial item. Verify the match and packaging unit before comparing offers. |
| Physical stock | Stock physique | Quantity recorded as present at a location. |
| Available stock | Stock disponible | Quantity the ERP reports as available under its allocation rules. Record the location, unit and observation time. Stale or missing data means availability is unconfirmed. |
| Supplier offer | Offre fournisseur | Supplier’s commercial terms and availability for an item. External availability is separate from local stock. |

## How the records relate

The arrows show how records relate in the breakdown pilot. A report can arrive before the machine is identified. One request can remain open across several visits.

```mermaid
flowchart TD
    Customer["Customer organization"] -->|"operates"| Site["Site"]
    Site -->|"hosts"| Machine["Installed machine"]
    Machine -->|"is an instance of"| Model["Machine model"]
    Report["Breakdown report"] -->|"can be linked to"| Request["Service request"]
    Request -->|"concerns, once identified"| Machine
    Request -->|"can lead to"| Order["Work order"]
    Order -->|"defines the scope of"| Visit["Intervention"]
    Order -->|"can have"| Assignment["Assignment"]
    Assignment -->|"identifies"| Technician["Technician or subcontractor"]
    Visit -->|"documented in"| Record["Intervention report"]
    Record -->|"can identify"| Action["Follow-up action"]
    Request -->|"can have"| Update["Customer update"]
    Update -->|"tracked per recipient through"| Attempt["Delivery attempt"]
```

Before confirming an assignment, the dispatcher checks the work order, applicable coverage or commercial authorization, and any required technical clearance. Support selects verified facts from the intervention report for a separate update to authorized recipients.

### Example — two visits to the same bagging machine

Support links a second call about *l’ensacheuse de la ligne 3* to the existing request after verifying the caller’s access and confirming the machine and fault. The first intervention report records a required part. Procurement checks availability and the dispatcher owns rescheduling. The request remains open.

The customer sees « La première intervention est terminée. Nous attendons une pièce. La date de la prochaine visite reste à confirmer. » Support records the delivery outcome separately.

At the second visit, the technician records that the fault is resolved. Both visits fall within the same work order in this example. The service manager checks for outstanding actions, publication of the final update, successful notification and any required customer acceptance before closing the request as resolved.

## Relationships to confirm

| Question | Decision owner |
|---|---|
| Can one incident affect several machines under one request? When does a newly discovered fault require a separate request? | Support lead and maintenance engineer |
| When does additional work require another work order or a revised authorization? | Service manager and contract administrator |
| Which cases require an explicit access grant or acceptance of completed work? | Customer maintenance manager and service manager |
| How are manufacturer, ERP and supplier references matched across packaging units? When does a stock observation become stale? | ERP administrator and procurement lead |

The [remaining discovery questions](business-vision-and-scope.md#8-delivery-constraints-and-remaining-discovery) also cover exceptional work, disputed outcomes, deadlines and site connectivity.
