package lab.shop.secured.service;

import lab.contracts.shop.model.User;
import lab.shop.api.exception.NotFoundException;
import lab.shop.api.security.AuthUtils;
import lab.shop.application.model.UserProfile;
import lab.shop.application.repository.UserRepository;
import lab.shop.application.service.UserService;
import lab.shop.logging.DecisionLog.Decision;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("protected")
@RequiredArgsConstructor
public class ProtectedUserService implements UserService {

    private static final String POLICY_OBJECT_OWNER = "shop.object-owner";

    private final UserRepository userRepository;

    @Override
    public User getUser(Long userId) {
        ProtectedInputValidator.requireValidId(userId, "userId");
        long registeredId = AuthUtils.getUserId();
        if (registeredId != userId) {
            ProtectedInputValidator.recordSecurityDecision(POLICY_OBJECT_OWNER, Decision.BLOCK, "OWNER_MISMATCH");
            throw new NotFoundException("Пользователь не найден");
        }
        ProtectedInputValidator.recordSecurityDecision(POLICY_OBJECT_OWNER, Decision.ALLOW, "OWNER_MATCH");
        return userRepository.findProfile(userId)
                .map(UserProfile::toDto)
                .orElseThrow(() -> new NotFoundException("Пользователь не найден"));
    }
}