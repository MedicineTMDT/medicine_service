package com.ryo.identity.service.impl;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.genai.Client;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.Part;
import com.ryo.identity.dto.MedicationSchedule;
import com.ryo.identity.dto.request.CreatePrescriptionRequest;
import com.ryo.identity.dto.request.IntakeRequest;
import com.ryo.identity.dto.response.PrescriptionInfo;
import com.ryo.identity.dto.response.PrescriptionResponse;
import com.ryo.identity.entity.*;
import com.ryo.identity.exception.AppException;
import com.ryo.identity.exception.ErrorCode;
import com.ryo.identity.projection.PrescriptionProjection;
import com.ryo.identity.repository.DrugRepository;
import com.ryo.identity.repository.IntakeRepository;
import com.ryo.identity.repository.PrescriptionRepository;
import com.ryo.identity.repository.UserRepository;
import com.ryo.identity.service.IPrescriptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class PrescriptionServiceImpl implements IPrescriptionService {

    private final PrescriptionRepository prescriptionRepository;
    private final UserRepository userRepository;
    private final DrugRepository drugRepository;
    private final DrugInteractionServiceImpl drugInteractionService;
    private final IntakeRepository intakeRepository;
    private final EmailService emailService;
    private final Cloudinary cloudinary;
    private final CalendarService calendarService;

    private final RestClient geminiRestClient;
    private final String geminiModel;

    public PrescriptionResponse extractPrescriptionFromImage(MultipartFile file) {
        // check remaining tries
        String userId = SecurityContextHolder.getContext().getAuthentication().getName();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_EXISTED));
        Instant now = Instant.now();

        if (user.getLastTimeUsed() == null
                || !user.getLastTimeUsed().plus(24, ChronoUnit.HOURS).isAfter(now)) {
            user.setToken(5);
        }

        if (user.getToken() == null || user.getToken() <= 0) {
            throw new AppException(ErrorCode.INSUFFICIENT_TOKEN);
        }

        user.setToken(user.getToken() - 1);
        user.setLastTimeUsed(now);

        userRepository.save(user);


        log.info("extractPrescriptionFromImage");
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Jwt jwt = (Jwt) authentication.getPrincipal();
        String email = jwt.getClaim("email");

        String systemPrompt = """
        Bạn là AI chuyên đọc đơn thuốc từ hình ảnh.
        Nhiệm vụ: Trích xuất thông tin đơn thuốc từ hình ảnh và trả về JSON.
        
        Yêu cầu:
        - Chỉ trả về JSON thuần túy, không markdown, không giải thích
        - Nếu không đọc được thì trả về null
        
        Các enum hợp lệ:
        
        Usage (đường dùng):
          ORAL, SUBLINGUAL, CHEW, TOPICAL, EYE_DROPS, EAR_DROPS, NASAL_DROPS, IM, IV, SC, RECTAL, VAGINAL
        
        MedicineForm (dạng thuốc):
          TABLET (Viên), POWDER (Gói/Bột), VIAL (Ống), SYRUP (Lọ/Siro), TUBE (Tuýp), BOTTLE (Chai)
        
        DosageUnit (đơn vị liều):
          MG, MCG, G, IU, ML, PERCENT
        
        Timing (thời điểm dùng thuốc):
          MORNING, NOON, AFTERNOON, EVENING, BEDTIME
        
        Note (ghi chú uống thuốc):
          BEFORE_MEAL, AFTER_MEAL, WITH_MEAL, WITH_WATER, AVOID_ALCOHOL, AVOID_DAIRY
        
        Format output (chỉ JSON, không markdown):
        {
          "name": "Tên đơn thuốc hoặc tên bệnh nhân nếu có",
          "description": "Mô tả ngắn đơn thuốc nếu có, hoặc null",
          "userId": null,
          "patientEmailAddress": "%s",
          "startDate": "YYYY-MM-DD hoặc null nếu không có",
          "message": "Lời nhắn từ bác sĩ nếu có, hoặc null",
          "diagnosisNote": "Chẩn đoán bệnh nếu có, hoặc null",
          "info": null,
          "intakes": [
            {
              "drugName": "Tên thuốc",
              "drugId": null,
              "total": 10,
              "unit": "MG",
              "quantitative": 500,
              "medicineForm": "TABLET",
              "usage": "ORAL",
              "timingList": [
                { "timing": "MORNING", "quantity": 1 },
                { "timing": "EVENING", "quantity": 1 }
              ],
              "noteList": ["BEFORE_MEAL"]
            }
          ]
        }
        """.formatted(email);
        byte[] imageBytes = new byte[0];
        try {
            imageBytes = file.getBytes();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        String base64Image = Base64.getEncoder().encodeToString(imageBytes);
        String mimeType = file.getContentType();
        Map<String, Object> body = Map.of(
                "system_instruction", Map.of(
                        "parts", List.of(Map.of("text", systemPrompt))
                ),
                "contents", List.of(
                        Map.of("parts", List.of(
                                Map.of(
                                        "inline_data", Map.of(
                                                "mime_type", mimeType,
                                                "data", base64Image
                                        )
                                ),
                                Map.of("text", "Hãy đọc đơn thuốc trong hình và trả về JSON theo đúng format yêu cầu.")
                        ))
                )
        );

        try {
            Map response = geminiRestClient.post()
                    .uri("/{model}:generateContent", geminiModel)
                    .body(body)
                    .retrieve()
                    .body(Map.class);

            List<Map> candidates = (List<Map>) response.get("candidates");
            Map content = (Map) candidates.get(0).get("content");
            List<Map> parts = (List<Map>) content.get("parts");
            String rawText = (String) parts.get(0).get("text");

            rawText = rawText.trim()
                    .replaceAll("(?s)```json", "")
                    .replaceAll("```", "")
                    .trim();

            if (rawText.equalsIgnoreCase("null") || rawText.isEmpty()) {
                log.warn("Gemini returned null or empty response");
                return null;
            }

            Map uploadResult = cloudinary.uploader().upload(
                    file.getBytes(),
                    ObjectUtils.asMap("resource_type", "auto")
            );
            // Lấy URL ảnh
            String url = uploadResult.get("secure_url").toString();

            ObjectMapper mapper = new ObjectMapper();
            mapper.registerModule(new JavaTimeModule());
            mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
            PrescriptionResponse response_ = mapper.readValue(rawText, PrescriptionResponse.class);
            response_.setImage(url);
            return response_;
        } catch (Exception e) {
            log.error("Gemini scan error: {}", e.getMessage());
            return null;
        }
    }

    public String ask(String prompt) {
        try {
            Map<String, Object> body = Map.of(
                    "contents", List.of(
                            Map.of("parts", List.of(
                                    Map.of("text", prompt)
                            ))
                    )
            );

            Map response = geminiRestClient.post()
                    .uri("/{model}:generateContent", geminiModel)
                    .body(body)
                    .retrieve()
                    .body(Map.class);

            List<Map> candidates = (List<Map>) response.get("candidates");
            Map content = (Map) candidates.get(0).get("content");
            List<Map> parts = (List<Map>) content.get("parts");
            return (String) parts.get(0).get("text");

        } catch (Exception e) {
            log.error("Gemini error: {}", e.getMessage());
            throw new RuntimeException("AI service error: " + e.getMessage());
        }
    }

    // Có system prompt
    public String askWithSystem(String systemPrompt, String userMessage) {
        Map<String, Object> body = Map.of(
                "system_instruction", Map.of(
                        "parts", List.of(Map.of("text", systemPrompt))
                ),
                "contents", List.of(
                        Map.of("parts", List.of(
                                Map.of("text", userMessage)
                        ))
                )
        );

        Map response = geminiRestClient.post()
                .uri("/{model}:generateContent", geminiModel)
                .body(body)
                .retrieve()
                .body(Map.class);

        List<Map> candidates = (List<Map>) response.get("candidates");
        Map content = (Map) candidates.get(0).get("content");
        List<Map> parts = (List<Map>) content.get("parts");
        return (String) parts.get(0).get("text");
    }

    @Override
    @PreAuthorize("hasAnyAuthority('USER', 'MED', 'ADMIN')")
    public Prescription createPrescription(CreatePrescriptionRequest request) {
        String userId = SecurityContextHolder.getContext().getAuthentication().getName();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_EXISTED));

        // validate constraint
//        for(IntakeRequest intakeRequest: request.intakes()){
//            int sum = 0;
//            for(MedicationSchedule item: intakeRequest.timingList()){
//                sum+=item.getQuantity();
//            }
//            if(sum > intakeRequest.total()){
//                throw new AppException(ErrorCode.INVALID_PRESCRIPTION);
//            }
//        }
        // build Intake here
        Map<LocalDateTime, List<Map<String, Object>>> seen = new HashMap<>();
        LocalDateTime max = LocalDateTime.MIN;
        
        for(IntakeRequest intakeRequest: request.intakes()){
            String drugName = intakeRequest.drugName();
            String drugId = intakeRequest.drugId();
            int total = intakeRequest.total();
            LocalDate drugStartDate = request.startDate(); // Each drug starts from original start date

            if (intakeRequest.total() <= 0) {
                throw new AppException(
                        ErrorCode.INVALID_PRESCRIPTION_TOTAL,
                        String.format(
                                "Drug '%s' (ID: %s): prescribed total quantity must be greater than zero",
                                drugName, drugId
                        )
                );
            }

            if (intakeRequest.timingList() == null
                    || intakeRequest.timingList().isEmpty()) {
                throw new AppException(
                        ErrorCode.INVALID_PRESCRIPTION_TIMING_LIST,
                        String.format(
                                "Drug '%s' (ID: %s): timing list is empty",
                                drugName, drugId
                        )
                );
            }

            int totalDailyQuantity = 0;

            for (MedicationSchedule schedule : intakeRequest.timingList()) {

                if (schedule.getTiming() == null) {
                    throw new AppException(
                            ErrorCode.INVALID_PRESCRIPTION_TIMING,
                            String.format(
                                    "Drug '%s' (ID: %s): timing is missing",
                                    drugName, drugId
                            )
                    );
                }

                if (schedule.getQuantity() < 0) {
                    throw new AppException(
                            ErrorCode.INVALID_PRESCRIPTION_DOSAGE,
                            String.format(
                                    "Drug '%s' (ID: %s): dosage at %s cannot be negative (received: %d)",
                                    drugName,
                                    drugId,
                                    schedule.getTiming(),
                                    schedule.getQuantity()
                            )
                    );
                }

                totalDailyQuantity += schedule.getQuantity();
            }

            if (totalDailyQuantity == 0) {
                throw new AppException(
                        ErrorCode.EMPTY_PRESCRIPTION_SCHEDULE,
                        String.format(
                                "Drug '%s' (ID: %s): all scheduled dosages are zero. At least one timing must have a dosage greater than zero",
                                drugName, drugId
                        )
                );
            }

            while(total > 0){
                boolean anyDoseGiven = false;
                
                // Process all timings for the current day
                for(MedicationSchedule medicationSchedule: intakeRequest.timingList()){
                    if(total - medicationSchedule.getQuantity() >= 0){
                        // Create key for seen map
                        LocalDateTime key = drugStartDate.atTime(medicationSchedule.getTiming().getTime());
                        if(key.isAfter(max)){
                            max = key;
                        }
                        Map<String, Object> innerMap = new HashMap<>();
                        innerMap.put("drugName", intakeRequest.drugName());
                        innerMap.put("drugId", intakeRequest.drugId());
                        innerMap.put("usage", intakeRequest.usage());
                        innerMap.put("medicineForm", intakeRequest.medicineForm());
                        innerMap.put("noteList", intakeRequest.noteList());
                        innerMap.put("quantitative", intakeRequest.quantitative());
                        innerMap.put("unit", intakeRequest.unit());
                        
                        if(seen.containsKey(key)){
                            seen.get(key).add(innerMap);
                        } else {
                            seen.put(key, new ArrayList<>(List.of(innerMap)));
                        }
                        
                        total -= medicationSchedule.getQuantity();
                        anyDoseGiven = true;
                    } else {
                        break;
                    }
                }
                
                // Only advance to next day after processing all timings for current day
                if(anyDoseGiven){
                    drugStartDate = drugStartDate.plusDays(1);
                } else {
                    break; // Safety exit if no doses could be given
                }
            }
        }
        Map<String, Object> prescriptionInfo = request.info() != null ? new java.util.HashMap<>(request.info()) : new java.util.HashMap<>();
        if (request.image() != null && !request.image().isEmpty()) {
            prescriptionInfo.put("image", request.image());
        }

        Prescription prescription = Prescription.builder()
                .name(request.name())
                .description(request.description())
                .startDate(request.startDate())
                .endDate(max.toLocalDate())
                .message(request.message())
                .diagnosisNote(request.diagnosisNote())
                .info(prescriptionInfo)
                .user(user)
                .build();
        List<Intake> intakeList = new ArrayList<>();
        for(Map.Entry<LocalDateTime,List<Map<String, Object>>> item: seen.entrySet()){
            Intake intake = Intake.builder()
                    .prescription(prescription)
                    .time(item.getKey())
                    .status(false)
                    .info(item.getValue())
                    .build();
            intakeList.add(intake);
        }

        prescription.setIntakes(intakeList);
        prescription.setOrgPrescriptionId("");

        boolean isPatientRole = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(auth -> auth.getAuthority().equals("USER"));

        if (isPatientRole) {
            prescription.setActivate(true);
            prescription.setPatient(user); // Patient is themselves

//            createGoogleCalendarIntake(intakeList, user);
            return prescriptionRepository.save(prescription);
        }

        prescription.setActivate(false);
        if(request.patientEmailAddress() == null || request.patientEmailAddress().isBlank() || request.patientEmailAddress().isEmpty()){
//            createGoogleCalendarIntake(intakeList, user);
            return prescriptionRepository.save(prescription);
        }

        User patient = userRepository.findByEmail(request.patientEmailAddress())
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_EXISTED));
        prescription.setPatient(patient);

        Prescription result = prescriptionRepository.save(prescription);
//        emailService.sendPrescriptionConfirmationEmail
//                (patient,user.getFirstName(),result.getId());
//        createGoogleCalendarIntake(intakeList, user);
        return result;
    }

    @Override
    public Prescription copyPrescription(String prescriptionId) {
        String userId = SecurityContextHolder.getContext()
                .getAuthentication()
                .getName();
        Prescription check = prescriptionRepository
                .findByPatient_IdAndOrgPrescriptionIdAndActivateTrue(userId, prescriptionId);
        if (check != null && check.getEndDate().isAfter(LocalDate.now())){
            throw new AppException(ErrorCode.DUPLICATE_ACTIVE_PRESCRIPTION);
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_EXISTED));

        Prescription original = prescriptionRepository.findById(prescriptionId)
                .orElseThrow(() -> new AppException(ErrorCode.PRESCRIPTION_NOT_FOUND));

        LocalDate newStartDate = LocalDate.now();

        long dayOffset = java.time.temporal.ChronoUnit.DAYS.between(
                original.getStartDate(),
                newStartDate
        );

        Prescription copy = Prescription.builder()
                .name(original.getName())
                .description(original.getDescription())
                .startDate(newStartDate)
                .endDate(
                        original.getEndDate() != null
                                ? original.getEndDate().plusDays(dayOffset)
                                : null
                )
                .message(original.getMessage())
                .diagnosisNote(original.getDiagnosisNote())
                .info(original.getInfo())
                .user(original.getUser())
                .patient(user)
                .build();

        List<Intake> copiedIntakes = new ArrayList<>();

        for (Intake intake : original.getIntakes()) {

            Intake clonedIntake = Intake.builder()
                    .time(intake.getTime().plusDays(dayOffset)) // shift ngày
                    .status(false) // reset trạng thái
                    .info(intake.getInfo())
                    .prescription(copy)
                    .build();

            copiedIntakes.add(clonedIntake);
        }

        copy.setIntakes(copiedIntakes);
        copy.setActivate(true);
        copy.setOrgPrescriptionId(prescriptionId);
        return prescriptionRepository.save(copy);
    }

    @Override
    public Page<PrescriptionProjection> searchByName(String name, Pageable pageable) {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();
        String userId = authentication.getName();
        boolean isUser = authentication.getAuthorities().stream()
                .anyMatch(auth -> auth.getAuthority().equals("USER"));
        if(isUser){
            return prescriptionRepository.findByPatient_IdAndNameContainingIgnoreCaseAndActivateTrue(userId, name, pageable);
        }
        return prescriptionRepository.findByUser_IdAndNameContainingIgnoreCase(userId, name, pageable);
    }

    @Override
    public Page<PrescriptionProjection> searchByDate(LocalDate start, LocalDate end, Pageable pageable) {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();
        String userId = authentication.getName();
        boolean isUser = authentication.getAuthorities().stream()
                .anyMatch(auth -> auth.getAuthority().equals("USER"));
        if(isUser){
            return prescriptionRepository.
                    findByPatient_IdAndStartDateGreaterThanEqualAndEndDateLessThanEqualAndActivateTrue
                            (userId, start, end, pageable);
        }
        return prescriptionRepository
                .findByUser_IdAndStartDateGreaterThanEqualAndEndDateLessThanEqual
                        (userId, start, end, pageable);
    }

    @Override
    public PrescriptionInfo getPrescriptionReview(List<Integer> listDrug) {
        List<Map<String,Map<String, Object>>> info = new ArrayList<>();
        List<Map<String, Object>> drugInteractionResponseList = new ArrayList<>();
        Set<String> selectedIngredients = new HashSet<>();
        for (Integer drugId : listDrug) {
            Drug drug = drugRepository.findById(drugId)
                    .orElseThrow(() -> new AppException(ErrorCode.DRUG_NOT_EXIST));
            Map<String, Object> innerMap = drug.getInfo();
            Map<String, Map<String, Object>> outerMap = new HashMap<>();
            outerMap.put(drug.getName(), innerMap);
            info.add(outerMap);

            Set<String> ingredientIds = drug.getMergedIngredients().stream()
                    .map(MergedIngredient::getName)
                    .collect(Collectors.toSet());
            selectedIngredients.addAll(ingredientIds);
            List<DrugInteraction> interactionList =
                    drugInteractionService.getByListIngredientName(ingredientIds.stream().toList());

            for(DrugInteraction interaction: interactionList){
                String ing1 = interaction.getHoatChat1Name();
                String ing2 = interaction.getHoatChat2Name();
                boolean matchedFromSelected =
                        selectedIngredients.contains(ing1) && selectedIngredients.contains(ing2);

                Map<String, Object> drugInteraction = new HashMap<>();
                drugInteraction.put("mucDoNghiemTrong", interaction.getMucDoNghiemTrong());
                drugInteraction.put("hauQuaCuaTuongTac", interaction.getHauQuaCuaTuongTac());
                drugInteraction.put("coCheTuongTac", interaction.getCoCheTuongTac());
                drugInteraction.put("xuTriTuongTac", interaction.getXuTriTuongTac());
                drugInteraction.put("matchedFromSelected", matchedFromSelected);
                drugInteractionResponseList.add(drugInteraction);
            }

        }
        return PrescriptionInfo.builder()
                .info(info)
                .drugInteractionResponseList(drugInteractionResponseList)
                .build();

    }

    @Override
    public Prescription getById(String prescriptionId) {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();
        String userId = authentication.getName();
        boolean isUser = authentication.getAuthorities().stream()
                .anyMatch(auth -> auth.getAuthority().equals("USER"));
        if(isUser){
            return prescriptionRepository
                    .findByPatient_IdAndId(userId,prescriptionId)
                    .orElseThrow(() -> new AppException(ErrorCode.PRESCRIPTION_NOT_FOUND));
        }
        return prescriptionRepository
                .findByUser_IdAndId(userId,prescriptionId)
                .orElseThrow(() -> new AppException(ErrorCode.PRESCRIPTION_NOT_FOUND));
    }

    @Override
    public Intake updateIntakeById(String id){
        Intake intake = intakeRepository.findById(id).orElseThrow(
                () -> new AppException(ErrorCode.NOT_FOUND)
        );
        intake.setStatus(true);
        intakeRepository.save(intake);
        return intake;
    }

    @Override
    public void accept_prescription(String prescriptionId) {
        String userId = SecurityContextHolder.getContext().getAuthentication().getName();
        User user = userRepository.findById(userId).orElseThrow(
                () -> new AppException(ErrorCode.USER_NOT_EXISTED)
        );
        Prescription prescription = prescriptionRepository.findById(prescriptionId)
                .orElseThrow(() -> new AppException(ErrorCode.PRESCRIPTION_NOT_FOUND));
        prescription.setActivate(true);
        prescription.setPatient(user);
        prescriptionRepository.save(prescription);
    }

    @Override
    @PreAuthorize("hasAnyAuthority('MED', 'ADMIN')")
    public void doctor_delete_prescription(String prescriptionId){
        String userId = SecurityContextHolder.getContext().getAuthentication().getName();
        Prescription prescription = prescriptionRepository
                .findByUser_IdAndId(userId, prescriptionId)
                .orElseThrow(()-> new AppException(ErrorCode.PRESCRIPTION_NOT_FOUND))
                ;
        prescriptionRepository.delete(prescription);
    }

    @Override
    @PreAuthorize("hasAnyAuthority('USER')")
    public void user_delete_prescription(String prescriptionId){
        String userId = SecurityContextHolder.getContext().getAuthentication().getName();
        Prescription prescription = prescriptionRepository
                .findByPatient_IdAndId(userId, prescriptionId)
                .orElseThrow(()-> new AppException(ErrorCode.PRESCRIPTION_NOT_FOUND))
                ;
        prescriptionRepository.delete(prescription);
    }

    @Override
    public Prescription update_message(String id, String message) {
        Prescription prescription = prescriptionRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.PRESCRIPTION_NOT_FOUND));
        
        Map<String, Object> info = prescription.getInfo();
        if (info == null) {
            info = new HashMap<>();
        }
        info.put("ai_analysis", message);
        prescription.setInfo(info);
        
        return prescriptionRepository.save(prescription);
    }

    private void createGoogleCalendarIntake(List<Intake> intakeList, User user) {
        ObjectMapper mapper = new ObjectMapper();

        boolean hasGoogleToken = user.getGoogleAccessToken() != null
                && user.getGoogleRefreshToken() != null;

        for (Intake intake : intakeList) {
            try {
                List<Map<String, Object>> info = intake.getInfo();

                String desc = info.stream()
                        .map(item -> {
                            List<String> parts = new ArrayList<>();
                            
                            Object drugName = item.get("drugName");
                            if (drugName != null && !drugName.toString().isBlank()) {
                                parts.add("Drug Name: " + drugName);
                            }

                            Object medicineForm = item.get("medicineForm");
                            if (medicineForm != null && !medicineForm.toString().isBlank()) {
                                parts.add("Medicine Form: " + medicineForm);
                            }

                            Object usage = item.get("usage");
                            if (usage != null && !usage.toString().isBlank()) {
                                parts.add("Usage: " + usage);
                            }

                            Object noteObj = item.get("noteList");
                            if (noteObj instanceof List<?> noteList && !noteList.isEmpty()) {

                                String notes = noteList.stream()
                                        .filter(Objects::nonNull)
                                        .map(String::valueOf)
                                        .filter(s -> !s.isBlank())
                                        .collect(Collectors.joining(", "));

                                if (!notes.isBlank()) {
                                    parts.add("Notes: " + notes);
                                }
                            }

                            return String.join("\n", parts);
                        })
                        .filter(s -> !s.isBlank())
                        .collect(Collectors.joining("\n-------------------\n"));

                if (hasGoogleToken) {
                    calendarService.addEventToGoogleCalendar(
                            user.getGoogleAccessToken(),
                            user.getGoogleRefreshToken(),
                            intake.getPrescription().getName(),
                            desc,
                            intake.getTime()
                    );
                } else {
                    String link = calendarService.generateGoogleCalendarLink(
                            intake.getPrescription().getName(),
                            desc,
                            intake.getTime()
                    );
                    log.info("Calendar link: {}", link);
                }

            } catch (Exception e) {
                log.error("Failed to create calendar event for intake {}: {}",
                        intake.getId(), e.getMessage());
            }
        }
    }
}
